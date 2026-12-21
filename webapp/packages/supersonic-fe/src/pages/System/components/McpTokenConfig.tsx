import styles from '../style.less';
import { Button, Form, Input, message, Modal, Popconfirm, Select, Space, Switch, Table, Tag } from 'antd';
import { CopyOutlined } from '@ant-design/icons';
import React, { useEffect, useMemo, useState } from 'react';
import {
  createMcpToken,
  deleteMcpToken,
  getMcpDatasourceList,
  getMcpDatasourceMetadata,
  listMcpTokens,
  revealMcpToken,
  rotateMcpToken,
  updateMcpToken,
} from '../services';

type ModelOptionGroup = {
  label: string;
  options: { label: string; value: number }[];
};

const McpTokenConfig: React.FC = () => {
  const [tokens, setTokens] = useState<any[]>([]);
  const [modelGroups, setModelGroups] = useState<ModelOptionGroup[]>([]);
  const [modalVisible, setModalVisible] = useState(false);
  const [editing, setEditing] = useState<any>(null);
  const [plainToken, setPlainToken] = useState<string>('');
  const [saving, setSaving] = useState(false);
  const [form] = Form.useForm();
  const selectedModelIds: number[] = Form.useWatch('modelIds', form) || [];

  const modelDatasourceMap = useMemo(() => {
    const map: Record<number, string> = {};
    modelGroups.forEach((group) => {
      group.options.forEach((option) => {
        map[option.value] = group.label;
      });
    });
    return map;
  }, [modelGroups]);

  const modelNameMap = useMemo(() => {
    const map: Record<number, string> = {};
    modelGroups.forEach((group) => {
      group.options.forEach((option) => {
        map[option.value] = option.label;
      });
    });
    return map;
  }, [modelGroups]);

  const derivedDatasources = useMemo(() => {
    const names = new Set<string>();
    selectedModelIds.forEach((modelId) => {
      const name = modelDatasourceMap[modelId];
      if (name) {
        names.add(name);
      }
    });
    return Array.from(names);
  }, [selectedModelIds, modelDatasourceMap]);

  const queryTokens = async () => {
    const { code, data, msg } = await listMcpTokens();
    if (code === 200) {
      setTokens(data || []);
    } else {
      message.error(msg);
    }
  };

  const queryModelGroups = async () => {
    const { code, data } = await getMcpDatasourceList();
    if (code !== 200 || !Array.isArray(data)) {
      return;
    }
    const groups: ModelOptionGroup[] = [];
    for (const datasource of data) {
      const metadataResp = await getMcpDatasourceMetadata(datasource.id);
      const models = metadataResp?.data?.models || [];
      if (!models.length) {
        continue;
      }
      groups.push({
        label: datasource.name,
        options: models.map((model: any) => ({
          label: model.name || model.bizName,
          value: model.id,
        })),
      });
    }
    setModelGroups(groups);
  };

  useEffect(() => {
    queryTokens();
    queryModelGroups();
  }, []);

  const copyText = async (text: string) => {
    try {
      await navigator.clipboard.writeText(text);
      message.success('已复制');
    } catch (e) {
      message.error('复制失败，请手动复制');
    }
  };

  const openCreateModal = () => {
    setEditing(null);
    form.resetFields();
    form.setFieldsValue({ name: '', modelIds: [] });
    setModalVisible(true);
  };

  const openEditModal = (record: any) => {
    setEditing(record);
    form.resetFields();
    form.setFieldsValue({ name: record.name, modelIds: record.modelIds || [] });
    setModalVisible(true);
  };

  const submitModal = async () => {
    const values = await form.validateFields();
    setSaving(true);
    try {
      if (editing) {
        const { code, msg } = await updateMcpToken({
          id: editing.id,
          name: values.name,
          modelIds: values.modelIds,
        });
        if (code === 200) {
          message.success('保存成功');
          setModalVisible(false);
          queryTokens();
        } else {
          message.error(msg);
        }
      } else {
        const { code, data, msg } = await createMcpToken({
          name: values.name,
          modelIds: values.modelIds,
        });
        if (code === 200) {
          setModalVisible(false);
          setPlainToken(data.token);
          queryTokens();
        } else {
          message.error(msg);
        }
      }
    } finally {
      setSaving(false);
    }
  };

  const toggleToken = async (record: any, checked: boolean) => {
    const { code, msg } = await updateMcpToken({
      id: record.id,
      status: checked ? 1 : 2,
    });
    if (code === 200) {
      queryTokens();
    } else {
      message.error(msg);
    }
  };

  const copyToken = async (record: any) => {
    const { code, data, msg } = await revealMcpToken(record.id);
    if (code === 200) {
      copyText(data.token);
    } else {
      message.error(msg);
    }
  };

  const rotateToken = async (record: any) => {
    const { code, data, msg } = await rotateMcpToken(record.id);
    if (code === 200) {
      setPlainToken(data.token);
      queryTokens();
    } else {
      message.error(msg);
    }
  };

  const removeToken = async (record: any) => {
    const { code, msg } = await deleteMcpToken(record.id);
    if (code === 200) {
      queryTokens();
    } else {
      message.error(msg);
    }
  };

  const columns: any[] = [
    {
      dataIndex: 'name',
      title: '名称',
      width: 160,
    },
    {
      dataIndex: 'maskedToken',
      title: 'Token',
      width: 240,
      render: (value: string, record: any) => (
        <Space>
          <span style={{ fontFamily: 'monospace' }}>{value}</span>
          <a onClick={() => copyToken(record)}>复制</a>
        </Space>
      ),
    },
    {
      dataIndex: 'modelIds',
      title: '绑定模型',
      render: (modelIds: number[]) =>
        modelIds && modelIds.length
          ? modelIds.map((id) => modelNameMap[id] || id).join('、')
          : '-',
    },
    {
      dataIndex: 'databases',
      title: '数据源（自动带出）',
      render: (databases: any[]) =>
        databases && databases.length
          ? databases.map((item) => item.name || item.id).join('、')
          : '-',
    },
    {
      dataIndex: 'status',
      title: '启用',
      width: 100,
      render: (_: any, record: any) => (
        <Switch
          size="small"
          checked={record.status === 1}
          onChange={(checked) => toggleToken(record, checked)}
        />
      ),
    },
    {
      title: '操作',
      dataIndex: 'x',
      width: 200,
      render: (_: any, record: any) => (
        <Space>
          <a onClick={() => openEditModal(record)}>编辑</a>
          <Popconfirm
            title="轮换后旧 token 立即失效，确认轮换？"
            okText="是"
            cancelText="否"
            onConfirm={() => rotateToken(record)}
          >
            <a>轮换</a>
          </Popconfirm>
          <Popconfirm
            title="确认删除该 token？"
            okText="是"
            cancelText="否"
            onConfirm={() => removeToken(record)}
          >
            <a>删除</a>
          </Popconfirm>
        </Space>
      ),
    },
  ];

  return (
    <div style={{ marginTop: 20 }}>
      <div style={{ marginBottom: 12, color: '#888' }}>
        MCP 客户端使用 <Tag>Authorization: Bearer &lt;token&gt;</Tag> 连接
        <Tag>/mcp</Tag>（Streamable HTTP）或 <Tag>/api/mcp/sse</Tag>（HTTP+SSE）。
        每个 token 只能访问其绑定模型所属的数据源与模型。
      </div>
      <Button type="primary" onClick={openCreateModal} style={{ marginBottom: 12 }}>
        新建 MCP Token
      </Button>
      <Table
        rowKey="id"
        size="small"
        pagination={false}
        columns={columns}
        dataSource={tokens}
        className={styles.form}
      />
      <Modal
        open={modalVisible}
        title={editing ? '编辑 MCP Token' : '新建 MCP Token'}
        onCancel={() => setModalVisible(false)}
        onOk={submitModal}
        confirmLoading={saving}
        destroyOnClose
      >
        <Form form={form} layout="vertical">
          <Form.Item
            name="name"
            label="名称"
            rules={[{ required: true, message: '请输入 token 名称' }]}
          >
            <Input placeholder="例如：本地开发客户端" />
          </Form.Item>
          <Form.Item
            name="modelIds"
            label="绑定模型"
            rules={[{ required: true, message: '请选择允许访问的模型' }]}
          >
            <Select
              mode="multiple"
              allowClear
              showSearch
              optionFilterProp="label"
              placeholder="按数据源分组选择模型"
              options={modelGroups}
            />
          </Form.Item>
          <Form.Item label="数据源（由所选模型自动带出，只读）">
            <Input
              readOnly
              value={derivedDatasources.length ? derivedDatasources.join('、') : '未选择模型'}
            />
          </Form.Item>
        </Form>
      </Modal>
      <Modal
        open={!!plainToken}
        title="请保存 MCP Token"
        onCancel={() => setPlainToken('')}
        footer={
          <Space>
            <Button icon={<CopyOutlined />} onClick={() => copyText(plainToken)}>
              复制
            </Button>
            <Button type="primary" onClick={() => setPlainToken('')}>
              我已保存
            </Button>
          </Space>
        }
      >
        <div style={{ marginBottom: 12, color: '#d46b08' }}>
          明文 token 仅在创建或轮换时展示一次，请立即复制保存。
        </div>
        <Input.TextArea readOnly value={plainToken} autoSize={{ minRows: 2 }} />
      </Modal>
    </div>
  );
};

export default McpTokenConfig;
