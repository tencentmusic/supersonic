import { Form, Modal, Input, Select, Button, TreeSelect, message, Switch } from 'antd';
import { AgentToolType, AgentToolTypeEnum, MetricOptionType, QUERY_MODE_LIST } from './type';
import { useEffect, useState } from 'react';
import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import styles from './style.less';
import { traverseTree, uuid } from '@/utils/utils';
import { getModelList, getDatabaseList } from './service';
import { PluginType } from '../ChatPlugin/type';
import { getToolTypes } from './service';
import { getPluginList } from '../ChatPlugin/service';

const FormItem = Form.Item;

type Props = {
  editTool?: AgentToolType;
  onSaveTool: (tool: AgentToolType) => Promise<void>;
  onCancel: () => void;
};

const ToolModal: React.FC<Props> = ({ editTool, onSaveTool, onCancel }) => {
  const [toolType, setToolType] = useState<AgentToolTypeEnum>();
  const [modelList, setModelList] = useState<any[]>([]);
  const [saveLoading, setSaveLoading] = useState(false);
  const [examples, setExamples] = useState<{ id: string; question?: string }[]>([]);
  const [metricOptions, setMetricOptions] = useState<MetricOptionType[]>([]);
  const [plugins, setPlugins] = useState<PluginType[]>([]);
  const [databases, setDatabases] = useState<any[]>([]);
  const [toolTypesOptions, setToolTypesOptions] = useState<OptionsItem[]>([]);
  const [form] = Form.useForm();

  const initModelList = async () => {
    const res = await getModelList();
    const treeData = traverseTree(res.data, (node: any) => {
      node.title = node.name;
      node.value = node.type === 'DOMAIN' ? `DOMAIN_${node.id}` : node.id;
      node.checkable =
        node.type === 'DATASET' || (node.type === 'DOMAIN' && node.children?.length > 0);
    });
    setModelList([{ title: '默认', value: -1, type: 'DATASET' }, ...treeData]);
  };

  const initPluginList = async () => {
    const res = await getPluginList({});
    setPlugins(res.data || []);
  };

  const initDatabaseList = async () => {
    const res = await getDatabaseList();
    const list = (res.data || []).filter((item: any) => item.hasUsePermission);
    setDatabases(list);
  };

  useEffect(() => {
    initModelList();
    initPluginList();
    initDatabaseList();
    queryToolTypes();
  }, []);

  useEffect(() => {
    if (editTool) {
      form.setFieldsValue({
        ...editTool,
        plugins: editTool.plugins?.[0],
        allowMaintain: editTool.allowMaintain !== false,
      });
      setToolType(editTool.type);
      setExamples(
        (editTool.exampleQuestions || []).map((item) => ({ id: uuid(), question: item })),
      );
      setMetricOptions(editTool.metricOptions || []);
    } else {
      form.resetFields();
    }
  }, [editTool]);

  const queryToolTypes = async () => {
    const { code, data } = await getToolTypes();
    if (code === 200 && data) {
      const options = Object.keys(data).map((key: string) => {
        return {
          label: data[key],
          value: key,
        };
      });
      setToolTypesOptions(options);
    } else {
      message.error('获取工具类型失败');
    }
  };

  const layout = {
    labelCol: { span: 6 },
    wrapperCol: { span: 14 },
  };

  const onOk = async () => {
    const values = await form.validateFields();
    setSaveLoading(true);
    const isDatasource = values.type === AgentToolTypeEnum.DATASOURCE;
    await onSaveTool({
      id: editTool?.id,
      ...values,
      exampleQuestions: examples.map((item) => item.question).filter((item) => item),
      plugins: values.plugins ? [values.plugins] : undefined,
      databaseIds: isDatasource ? values.databaseIds : undefined,
      allowMaintain: isDatasource ? values.allowMaintain !== false : undefined,
      metricOptions: metricOptions.map((item) => ({ ...item, modelId: values.modelId })),
    });
    setSaveLoading(false);
  };

  return (
    <Modal
      open
      title={editTool ? '编辑工具' : '新建工具'}
      confirmLoading={saveLoading}
      width={800}
      maskClosable={false}
      onOk={onOk}
      onCancel={onCancel}
    >
      <Form {...layout} form={form}>
        <FormItem name="type" label="类型" rules={[{ required: true, message: '请选择工具类型' }]}>
          <Select options={toolTypesOptions} placeholder="请选择工具类型" onChange={setToolType} />
        </FormItem>
        <FormItem name="name" label="名称">
          <Input placeholder="请输入工具名称" />
        </FormItem>
        {toolType &&
          [
            AgentToolTypeEnum.NL2SQL_RULE,
            AgentToolTypeEnum.NL2SQL_LLM,
            AgentToolTypeEnum.DATASET,
          ].includes(toolType) && (
            <FormItem name="dataSetIds" label="数据集">
              <TreeSelect
                treeData={modelList}
                placeholder="请选择数据集"
                multiple
                treeCheckable
                allowClear
              />
            </FormItem>
          )}
        {[AgentToolTypeEnum.NL2SQL_LLM, AgentToolTypeEnum.DATASOURCE].includes(toolType) && (
          <FormItem name="exampleQuestions" label="示例问题">
            <div className={styles.paramsSection}>
              {examples.map((example) => {
                const { id, question } = example;
                return (
                  <div className={styles.filterRow} key={id}>
                    <Input
                      placeholder="示例问题"
                      value={question}
                      className={styles.questionExample}
                      onChange={(e) => {
                        example.question = e.target.value;
                        setExamples([...examples]);
                      }}
                      allowClear
                    />
                    <DeleteOutlined
                      onClick={() => {
                        setExamples(examples.filter((item) => item.id !== id));
                      }}
                    />
                  </div>
                );
              })}
              <Button
                onClick={() => {
                  setExamples([...examples, { id: uuid() }]);
                }}
              >
                <PlusOutlined />
                新增示例问题
              </Button>
            </div>
          </FormItem>
        )}
        {toolType === AgentToolTypeEnum.DATASOURCE && (
          <>
            <FormItem
              name="databaseIds"
              label="数据源"
              rules={[
                { required: true, type: 'array', min: 1, message: '请至少选择一个数据源' },
              ]}
            >
              <Select
                mode="multiple"
                placeholder="请选择数据源"
                options={databases.map((database) => ({
                  label: database.name,
                  value: database.id,
                }))}
                showSearch
                filterOption={(input, option) =>
                  ((option?.label ?? '') as string).toLowerCase().includes(input.toLowerCase())
                }
              />
            </FormItem>
            <FormItem
              name="allowMaintain"
              label="允许维护语义"
              valuePropName="checked"
              initialValue={true}
            >
              <Switch checkedChildren="允许" unCheckedChildren="只读" />
            </FormItem>
          </>
        )}
        {toolType === AgentToolTypeEnum.PLUGIN && (
          <FormItem name="plugins" label="插件">
            <Select
              placeholder="请选择插件"
              options={plugins.map((plugin) => ({ label: plugin.name, value: plugin.id }))}
              showSearch
              filterOption={(input, option) =>
                ((option?.label ?? '') as string).toLowerCase().includes(input.toLowerCase())
              }
              onChange={(value) => {
                const plugin = plugins.find((item) => item.id === value);
                if (plugin) {
                  form.setFieldsValue({ name: plugin.name });
                }
              }}
            />
          </FormItem>
        )}
        {toolType === AgentToolTypeEnum.NL2SQL_RULE && (
          <FormItem name="queryTypes" label="查询模式">
            <Select
              placeholder="请选择查询模式"
              options={QUERY_MODE_LIST}
              showSearch
              mode="multiple"
              filterOption={(input, option) =>
                ((option?.label ?? '') as string).toLowerCase().includes(input.toLowerCase())
              }
            />
          </FormItem>
        )}
      </Form>
    </Modal>
  );
};

export default ToolModal;
