import styles from '../style.less';
import {
  Button,
  Form,
  Input,
  message,
  Modal,
  Popconfirm,
  Select,
  Space,
  Switch,
  Table,
  Tag,
} from 'antd';
import { CopyOutlined } from '@ant-design/icons';
import React, { useEffect, useState } from 'react';
import {
  createMcpToken,
  deleteMcpToken,
  getMcpDatasourceList,
  listMcpTokens,
  revealMcpToken,
  rotateMcpToken,
  updateMcpToken,
} from '../services';

type DatasourceOption = {
  label: string;
  value: number;
};

const McpTokenConfig: React.FC = () => {
  const [tokens, setTokens] = useState<any[]>([]);
  const [datasourceOptions, setDatasourceOptions] = useState<DatasourceOption[]>([]);
  const [modalVisible, setModalVisible] = useState(false);
  const [editing, setEditing] = useState<any>(null);
  const [plainToken, setPlainToken] = useState<string>('');
  const [saving, setSaving] = useState(false);
  const [form] = Form.useForm();

  const queryTokens = async () => {
    const { code, data, msg } = await listMcpTokens();
    if (code === 200) {
      setTokens(data || []);
    } else {
      message.error(msg);
    }
  };

  const queryDatasources = async () => {
    const { code, data } = await getMcpDatasourceList();
    if (code !== 200 || !Array.isArray(data)) {
      return;
    }
    setDatasourceOptions(
      data.map((datasource: any) => ({
        label: datasource.name || String(datasource.id),
        value: datasource.id,
      })),
    );
  };

  useEffect(() => {
    queryTokens();
    queryDatasources();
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
    form.setFieldsValue({ name: '', databaseIds: [] });
    setModalVisible(true);
  };

  const openEditModal = (record: any) => {
    setEditing(record);
    const boundIds = Array.isArray(record.databases)
      ? record.databases.map((item: any) => item.id)
      : record.databaseIds || [];
    form.resetFields();
    form.setFieldsValue({ name: record.name, databaseIds: boundIds });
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
          databaseIds: values.databaseIds,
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
          databaseIds: values.databaseIds,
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

  const renderBoundDatasources = (record: any) => {
    const names = (record.databases || [])
      .map((item: any) => item.name)
      .filter((name: any) => !!name);
    if (names.length) {
      return names.join('、');
    }
    const ids = record.databaseIds || [];
    return ids.length ? ids.join('、') : '-';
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
      dataIndex: 'databases',
      title: '绑定数据源',
      render: (_: any, record: any) => renderBoundDatasources(record),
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
        <Tag>/mcp</Tag>（Streamable HTTP）或 <Tag>/api/mcp/sse</Tag>（HTTP+SSE）。 每个 token
        只能访问其绑定的数据源及其下的模型、指标、维度、表结构。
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
            label="绑定名称"
            rules={[{ required: true, whitespace: true, message: '请输入 token 名称' }]}
          >
            <Input placeholder="例如：本地开发客户端" />
          </Form.Item>
          <Form.Item
            name="databaseIds"
            label="绑定数据源"
            rules={[{ required: true, message: '请至少选择一个数据源' }]}
          >
            <Select
              mode="multiple"
              allowClear
              showSearch
              optionFilterProp="label"
              placeholder="搜索并选择允许访问的数据源"
              options={datasourceOptions}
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
