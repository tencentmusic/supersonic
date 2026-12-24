import React, { useEffect, useState } from 'react';
import {
  Alert,
  Button,
  Form,
  Input,
  Modal,
  Select,
  Space,
  Steps,
  Switch,
  Table,
  Tag,
  message,
} from 'antd';
import { useModel } from '@umijs/max';
import { getLlmList } from '@/services/system';
import {
  buildModelSchema,
  createModelBatch,
  getCatalogs,
  getDbNames,
  getTables,
} from '../../service';
import { EnumDataSourceType } from '../constants';
import {
  GeneratedFieldItem,
  normalizeGeneratedSchemaMap,
  toBackendFieldType,
  toFieldItems,
} from './generatedModel';

type Props = {
  open: boolean;
  databaseId?: number;
  catalog?: string;
  dbName?: string;
  tableName?: string;
  sql?: string;
  onCancel: () => void;
  onSuccess?: () => void;
};

type GeneratedItem = {
  tableKey: string;
  schema: {
    name?: string;
    bizName?: string;
    description?: string;
  };
  fields: GeneratedFieldItem[];
  selected: boolean;
};

const { Option } = Select;
const { TextArea } = Input;

const GeneratedModelModal: React.FC<Props> = ({
  open,
  databaseId,
  catalog,
  dbName,
  tableName,
  sql,
  onCancel,
  onSuccess,
}) => {
  const domainModel = useModel('SemanticModel.domainData');
  const modelModel = useModel('SemanticModel.modelData');
  const databaseModel = useModel('SemanticModel.databaseData');
  const { selectDomainId } = domainModel;
  const { MrefreshModelList } = modelModel;
  const { databaseConfigList } = databaseModel;

  const [selectedDatabaseId, setSelectedDatabaseId] = useState<number | undefined>(databaseId);
  const [step, setStep] = useState(0);
  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);
  const [optionsLoading, setOptionsLoading] = useState(false);
  const [catalogOptions, setCatalogOptions] = useState<string[]>([]);
  const [dbOptions, setDbOptions] = useState<string[]>([]);
  const [tableOptions, setTableOptions] = useState<string[]>([]);
  const [selectedTables, setSelectedTables] = useState<string[]>([]);
  const [currentCatalog, setCurrentCatalog] = useState(catalog || '');
  const [currentDb, setCurrentDb] = useState(dbName || '');
  const [generatedList, setGeneratedList] = useState<GeneratedItem[]>([]);
  const [errorMessage, setErrorMessage] = useState('');
  const [buildByLLM, setBuildByLLM] = useState<boolean>(false);
  const [chatModels, setChatModels] = useState<any[]>([]);
  const [chatModelId, setChatModelId] = useState<number | undefined>();

  const isSqlMode = Boolean(sql);
  const pinnedTable = isSqlMode ? undefined : tableName;
  const hasPinnedTable = Boolean(pinnedTable);

  useEffect(() => {
    if (!open) {
      return;
    }
    setStep(0);
    setErrorMessage('');
    queryChatModels();
    const currentDatabaseId = databaseId || selectedDatabaseId;
    if (currentDatabaseId) {
      queryCatalogs(currentDatabaseId);
    }
    if (currentDatabaseId && dbName) {
      queryTables(currentDatabaseId, catalog || '', dbName);
    }
  }, [open, databaseId, dbName, catalog]);

  useEffect(() => {
    if (buildByLLM && chatModelId === undefined && chatModels.length > 0) {
      setChatModelId(chatModels[0].id);
      setErrorMessage('');
    }
  }, [buildByLLM, chatModels]);

  const queryChatModels = async () => {
    const { code, data } = await getLlmList();
    setChatModels(code === 200 && Array.isArray(data) ? data : []);
  };

  const onBuildByLLMChange = (checked: boolean) => {
    setBuildByLLM(checked);
    setErrorMessage('');
    if (!checked) {
      setChatModelId(undefined);
      return;
    }
    if (chatModels.length === 0) {
      setErrorMessage('未找到可用的大模型，请先在大模型管理中配置大模型');
    } else if (chatModelId === undefined) {
      setChatModelId(chatModels[0].id);
    }
  };

  const onDatabaseChange = (value: number) => {
    setSelectedDatabaseId(value);
    setCurrentCatalog('');
    setCurrentDb('');
    setSelectedTables([]);
    setCatalogOptions([]);
    setDbOptions([]);
    setTableOptions([]);
    if (databaseId === undefined && value) {
      queryCatalogs(value);
    }
    if (value) {
      queryDbs(value, '');
    }
  };

  const queryCatalogs = async (id: number) => {
    setOptionsLoading(true);
    const { code, data } = await getCatalogs(id);
    setOptionsLoading(false);
    setCatalogOptions(code === 200 ? data || [] : []);
  };

  const queryDbs = async (id: number, selectedCatalog: string) => {
    setOptionsLoading(true);
    const { code, data } = await getDbNames(id, selectedCatalog);
    setOptionsLoading(false);
    setDbOptions(code === 200 ? data || [] : []);
  };

  const queryTables = async (id: number, selectedCatalog: string, selectedDb: string) => {
    setOptionsLoading(true);
    const { code, data } = await getTables(id, selectedCatalog, selectedDb);
    setOptionsLoading(false);
    setTableOptions(code === 200 ? data || [] : []);
  };

  const onCatalogChange = (value: string) => {
    setCurrentCatalog(value);
    setCurrentDb('');
    setSelectedTables([]);
    setTableOptions([]);
    const id = databaseId || selectedDatabaseId;
    if (id) {
      queryDbs(id, value);
    }
  };

  const onDbChange = (value: string) => {
    setCurrentDb(value);
    setSelectedTables([]);
    const id = databaseId || selectedDatabaseId;
    if (id) {
      queryTables(id, currentCatalog, value);
    }
  };

  const handleGenerate = async () => {
    const effectiveDatabaseId = databaseId || selectedDatabaseId;
    if (!effectiveDatabaseId) {
      message.warning('请先选择数据库连接');
      return;
    }
    if (isSqlMode) {
      if (!sql?.trim()) {
        message.warning('请输入SQL');
        return;
      }
    } else if (!hasPinnedTable) {
      if (!currentDb) {
        message.warning('请选择数据库');
        return;
      }
      if (!selectedTables.length) {
        message.warning('请选择需要生成模型的数据表');
        return;
      }
    }

    setLoading(true);
    setErrorMessage('');
    const requestData: Record<string, any> = {
      databaseId: effectiveDatabaseId,
      domainId: selectDomainId,
      catalog: currentCatalog || undefined,
      db: currentDb || undefined,
      ...(isSqlMode ? { sql } : { tables: hasPinnedTable ? [tableName] : selectedTables }),
      buildByLLM,
      ...(buildByLLM && chatModelId !== undefined ? { chatModelId } : {}),
    };
    let code = 0;
    let data: any;
    let msg = '';
    try {
      ({ code, data, msg } = await buildModelSchema(requestData));
    } catch (error: any) {
      msg = error?.message || '生成模型失败';
    } finally {
      setLoading(false);
    }
    if (code !== 200) {
      setErrorMessage(msg || '生成模型失败');
      return;
    }
    const list = normalizeGeneratedSchemaMap(data);
    if (!list.length) {
      message.warning('未生成出可用的模型结构，请检查数据表结构');
      return;
    }
    setGeneratedList(
      list.map(({ tableKey, schema }) => ({
        tableKey,
        schema: {
          name: schema.name,
          bizName: schema.bizName,
          description: schema.description,
        },
        fields: toFieldItems(schema.semanticColumns || []),
        selected: true,
      })),
    );
    setStep(1);
  };

  const updateField = (tableKey: string, fieldName: string, patch: Partial<GeneratedFieldItem>) => {
    setGeneratedList((preList) =>
      preList.map((item) => {
        if (item.tableKey !== tableKey) {
          return item;
        }
        return {
          ...item,
          fields: item.fields.map((field) =>
            field.fieldName === fieldName ? { ...field, ...patch } : field,
          ),
        };
      }),
    );
  };

  const updateSchema = (tableKey: string, patch: Partial<GeneratedItem['schema']>) => {
    setGeneratedList((preList) =>
      preList.map((item) =>
        item.tableKey === tableKey ? { ...item, schema: { ...item.schema, ...patch } } : item,
      ),
    );
  };

  const handleSave = async () => {
    const selectedItems = generatedList.filter((item) => item.selected);
    if (!selectedItems.length) {
      message.warning('请先生成模型');
      return;
    }
    setSaving(true);
    let successCount = 0;
    let failedCount = 0;
    for (const item of selectedItems) {
      const semanticColumns = item.fields
        .filter((field) => field.checked)
        .map((field) => ({
          columnName: field.fieldName,
          name: field.name,
          dataType: field.dataType,
          expr: field.expr || field.fieldName,
          comment: field.comment || '',
          filedType: toBackendFieldType(field.type),
          agg: field.type === EnumDataSourceType.MEASURES ? field.agg || 'SUM' : undefined,
        }));
      const params = {
        databaseId: databaseId || selectedDatabaseId,
        domainId: selectDomainId,
        ...(isSqlMode ? { sql } : { tables: [item.tableKey] }),
        db: currentDb || undefined,
        catalog: currentCatalog || undefined,
        modelSchema: {
          name: item.schema.name || item.tableKey,
          bizName: item.schema.bizName || item.tableKey,
          description: item.schema.description || '',
          semanticColumns,
        },
      };
      let code = 0;
      let msg = '';
      try {
        ({ code, msg } = await createModelBatch(params));
      } catch (error: any) {
        msg = error?.message || '';
      }
      if (code === 200) {
        successCount += 1;
      } else {
        failedCount += 1;
        message.error(msg || `保存模型失败: ${item.tableKey}`);
      }
    }
    setSaving(false);
    if (successCount > 0) {
      message.success(
        failedCount > 0
          ? `已保存 ${successCount} 个模型，${failedCount} 个失败`
          : `已保存 ${successCount} 个模型`,
      );
      if (selectDomainId) {
        await MrefreshModelList?.(selectDomainId);
      }
      onSuccess?.();
      if (failedCount === 0) {
        onCancel();
      }
    }
  };

  const buildDetailColumns = (tableKey: string): any[] => [
    {
      title: '字段',
      dataIndex: 'fieldName',
      width: 170,
      render: (value: string, record: GeneratedFieldItem) => (
        <Space>
          <input
            type="checkbox"
            checked={record.checked}
            onChange={(event) => updateField(tableKey, value, { checked: event.target.checked })}
          />
          <span>{value}</span>
        </Space>
      ),
    },
    {
      title: '中文名',
      dataIndex: 'name',
      width: 160,
      render: (value: string, record: GeneratedFieldItem) => (
        <Input
          value={value}
          onChange={(event) =>
            updateField(tableKey, record.fieldName, { name: event.target.value })
          }
        />
      ),
    },
    {
      title: '数据类型',
      dataIndex: 'dataType',
      width: 120,
    },
    {
      title: '语义类型',
      dataIndex: 'type',
      width: 140,
      render: (value: EnumDataSourceType, record: GeneratedFieldItem) => (
        <Select
          style={{ width: 120 }}
          value={value}
          onChange={(nextType) =>
            updateField(tableKey, record.fieldName, {
              type: nextType,
            })
          }
        >
          <Option value={EnumDataSourceType.CATEGORICAL}>维度</Option>
          <Option value={EnumDataSourceType.TIME}>时间</Option>
          <Option value={EnumDataSourceType.PARTITION_TIME}>数据时间</Option>
          <Option value={EnumDataSourceType.PRIMARY}>主键</Option>
          <Option value={EnumDataSourceType.FOREIGN}>外键</Option>
          <Option value={EnumDataSourceType.MEASURES}>度量</Option>
        </Select>
      ),
    },
    {
      title: '聚合方式',
      dataIndex: 'agg',
      width: 120,
      render: (value: string, record: GeneratedFieldItem) => {
        if (record.type !== EnumDataSourceType.MEASURES) {
          return '-';
        }
        return (
          <Select
            style={{ width: 110 }}
            value={value || 'SUM'}
            onChange={(nextAgg) => updateField(tableKey, record.fieldName, { agg: nextAgg })}
          >
            <Option value="SUM">SUM</Option>
            <Option value="MAX">MAX</Option>
            <Option value="MIN">MIN</Option>
            <Option value="AVG">AVG</Option>
            <Option value="COUNT">COUNT</Option>
            <Option value="COUNT_DISTINCT">COUNT_DISTINCT</Option>
          </Select>
        );
      },
    },
  ];

  const renderSelectStep = () => (
    <Form layout="vertical" style={{ marginTop: 16 }}>
      <Form.Item label="数据库连接" required={!databaseId}>
        <Select
          showSearch
          placeholder="请选择数据库连接"
          disabled={Boolean(databaseId)}
          value={databaseId || selectedDatabaseId}
          onChange={(value) => onDatabaseChange(value as number)}
          options={databaseConfigList.map((item: any) => ({
            label: item.name,
            value: item.id,
            type: item.type,
            hasUsePermission: item.hasUsePermission,
          }))}
        />
      </Form.Item>
      {isSqlMode ? (
        <Form.Item label="SQL">
          <TextArea value={sql} autoSize={{ minRows: 4, maxRows: 10 }} disabled />
        </Form.Item>
      ) : (
        <>
          <Form.Item label="Catalog">
            <Select
              showSearch
              allowClear
              placeholder="选择Catalog"
              loading={optionsLoading}
              value={currentCatalog || undefined}
              onChange={onCatalogChange}
              options={catalogOptions.map((item) => ({ label: item, value: item }))}
            />
          </Form.Item>
          <Form.Item label="数据库" required={!hasPinnedTable}>
            <Select
              showSearch
              placeholder="请选择数据库"
              loading={optionsLoading}
              value={currentDb || undefined}
              disabled={hasPinnedTable && Boolean(dbName)}
              onChange={onDbChange}
              options={dbOptions.map((item) => ({ label: item, value: item }))}
            />
          </Form.Item>
          <Form.Item label="数据表" required={!hasPinnedTable}>
            <Select
              mode="multiple"
              showSearch
              placeholder="请选择需要生成模型的数据表"
              loading={optionsLoading}
              disabled={hasPinnedTable}
              value={pinnedTable ? [pinnedTable] : selectedTables}
              onChange={(value) => setSelectedTables(value || [])}
              options={tableOptions.map((item) => ({ label: item, value: item }))}
            />
          </Form.Item>
        </>
      )}
      <Form.Item label="使用大模型增强">
        <Switch checked={buildByLLM} onChange={onBuildByLLMChange} />
      </Form.Item>
      {buildByLLM && (
        <Form.Item label="应用模型">
          <Select
            showSearch
            optionFilterProp="label"
            placeholder="请选择应用模型"
            value={chatModelId}
            onChange={(value) => setChatModelId(value as number)}
            options={chatModels.map((item: any) => ({ label: item.name, value: item.id }))}
          />
        </Form.Item>
      )}
      {errorMessage && <Alert type="error" message={errorMessage} showIcon />}
    </Form>
  );

  const renderPreviewStep = () => (
    <div style={{ maxHeight: 480, overflow: 'auto' }}>
      {generatedList.map((item) => (
        <div key={item.tableKey} style={{ marginBottom: 24 }}>
          <Space style={{ marginBottom: 8 }} wrap>
            <input
              type="checkbox"
              checked={item.selected}
              onChange={(event) =>
                setGeneratedList((preList) =>
                  preList.map((preItem) =>
                    preItem.tableKey === item.tableKey
                      ? { ...preItem, selected: event.target.checked }
                      : preItem,
                  ),
                )
              }
            />
            <Tag color="blue">{item.tableKey}</Tag>
            <Input
              style={{ width: 200 }}
              placeholder="模型中文名"
              value={item.schema.name}
              onChange={(event) => updateSchema(item.tableKey, { name: event.target.value })}
            />
            <Input
              style={{ width: 200 }}
              placeholder="模型英文名"
              value={item.schema.bizName}
              onChange={(event) => updateSchema(item.tableKey, { bizName: event.target.value })}
            />
            <Input
              style={{ width: 260 }}
              placeholder="模型描述"
              value={item.schema.description}
              onChange={(event) => updateSchema(item.tableKey, { description: event.target.value })}
            />
          </Space>
          <Table
            size="small"
            pagination={false}
            rowKey="fieldName"
            columns={buildDetailColumns(item.tableKey)}
            dataSource={item.fields}
          />
        </div>
      ))}
    </div>
  );

  return (
    <Modal
      title="自动生成模型"
      width={960}
      open={open}
      destroyOnClose
      onCancel={onCancel}
      footer={
        <Space>
          <Button onClick={onCancel}>取消</Button>
          {step === 0 ? (
            <Button type="primary" loading={loading} onClick={handleGenerate}>
              生成模型
            </Button>
          ) : (
            <Button type="primary" loading={saving} onClick={handleSave}>
              保存模型
            </Button>
          )}
        </Space>
      }
    >
      <Steps
        current={step}
        size="small"
        items={[{ title: '选择数据源' }, { title: '确认模型结构' }]}
      />
      {step === 0 && renderSelectStep()}
      {step === 1 && renderPreviewStep()}
    </Modal>
  );
};

export default GeneratedModelModal;
