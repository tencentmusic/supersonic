import { Alert, Button, Card, Empty, Space, Table, Tag } from 'antd';
import { useEffect, useState } from 'react';
import { MsgDataType } from '../../common/type';
import { chatExecute } from '../../service';

type Props = {
  data: MsgDataType;
  question: string;
  queryId?: number;
  parseId?: number;
  agentId?: number;
  conversationId?: number;
  chatMode?: string;
  databaseId?: number;
};

const STATUS_LABEL: Record<number, string> = {
  0: 'INITIALIZED',
  1: 'ONLINE',
  2: 'OFFLINE',
  3: 'DELETED',
};

const ACTION_LABEL: Record<string, string> = {
  READ: '查询',
  CREATE: '创建',
  UPDATE: '更新',
  DELETE: '删除',
  STATUS: '变更状态',
};

const ENTITY_LABEL: Record<string, string> = {
  MODEL: '模型',
  METRIC: '指标',
  DIMENSION: '维度',
  MODEL_RELA: '模型关系',
  SCHEMA_BUILD: '自动构建模型',
};

const formatStatus = (status?: number) => (status === undefined ? '-' : STATUS_LABEL[status] || String(status));

const formatJoinCondition = (condition: any) => {
  if (!condition) {
    return '';
  }
  return `${condition.leftField || ''} ${condition.operator || ''} ${condition.rightField || ''}`.trim();
};

const ModelsTable = ({ models }: { models: any[] }) => (
  <Table
    size="small"
    pagination={false}
    rowKey={(record: any) => String(record.id ?? record.name)}
    dataSource={models || []}
    locale={{ emptyText: <Empty description="该数据源下暂无模型" /> }}
    columns={[
      { title: '模型名称', dataIndex: 'name', key: 'name' },
      { title: 'bizName', dataIndex: 'bizName', key: 'bizName' },
      { title: '描述', dataIndex: 'description', key: 'description', render: (v: any) => v || '-' },
      { title: '状态', dataIndex: 'status', key: 'status', render: (v: number) => formatStatus(v) },
      { title: '字段数', dataIndex: 'fieldCount', key: 'fieldCount' },
      { title: '指标数', dataIndex: 'metricCount', key: 'metricCount' },
      { title: '维度数', dataIndex: 'dimensionCount', key: 'dimensionCount' },
    ]}
    expandable={{
      expandedRowRender: (record: any) => (
        <Space direction="vertical" style={{ width: '100%' }}>
          {record.metrics?.length > 0 && (
            <div>
              <b>指标</b>
              <MetricsTable metrics={record.metrics} showModel={false} />
            </div>
          )}
          {record.dimensions?.length > 0 && (
            <div>
              <b>维度</b>
              <DimensionsTable dimensions={record.dimensions} showModel={false} />
            </div>
          )}
          {!record.metrics?.length && !record.dimensions?.length && <span>暂无指标与维度</span>}
        </Space>
      ),
    }}
  />
);

const MetricsTable = ({ metrics, showModel = true }: { metrics: any[]; showModel?: boolean }) => (
  <Table
    size="small"
    pagination={false}
    rowKey={(record: any) => String(record.id ?? record.bizName)}
    dataSource={metrics || []}
    locale={{ emptyText: '暂无指标' }}
    columns={[
      ...(showModel ? [{ title: '所属模型', dataIndex: 'modelName', key: 'modelName' }] : []),
      { title: '指标名称', dataIndex: 'name', key: 'name' },
      { title: 'bizName', dataIndex: 'bizName', key: 'bizName' },
      { title: '描述', dataIndex: 'description', key: 'description', render: (v: any) => v || '-' },
      { title: '类型', dataIndex: 'type', key: 'type' },
      { title: '表达式', dataIndex: 'expr', key: 'expr' },
      { title: '聚合', dataIndex: 'defaultAgg', key: 'defaultAgg' },
      { title: '状态', dataIndex: 'status', key: 'status', render: (v: number) => formatStatus(v) },
    ] as any}
  />
);

const DimensionsTable = ({
  dimensions,
  showModel = true,
}: {
  dimensions: any[];
  showModel?: boolean;
}) => (
  <Table
    size="small"
    pagination={false}
    rowKey={(record: any) => String(record.id ?? record.bizName)}
    dataSource={dimensions || []}
    locale={{ emptyText: '暂无维度' }}
    columns={[
      ...(showModel ? [{ title: '所属模型', dataIndex: 'modelName', key: 'modelName' }] : []),
      { title: '维度名称', dataIndex: 'name', key: 'name' },
      { title: 'bizName', dataIndex: 'bizName', key: 'bizName' },
      { title: '描述', dataIndex: 'description', key: 'description', render: (v: any) => v || '-' },
      {
        title: '类型',
        key: 'type',
        render: (record: any) => record.semanticType || record.type || '-',
      },
      { title: '表达式', dataIndex: 'expr', key: 'expr' },
      { title: '状态', dataIndex: 'status', key: 'status', render: (v: number) => formatStatus(v) },
    ] as any}
  />
);

const RelationsTable = ({ relations }: { relations: any[] }) => (
  <Table
    size="small"
    pagination={false}
    rowKey={(record: any) => String(record.id ?? `${record.fromModelId}-${record.toModelId}`)}
    dataSource={relations || []}
    locale={{ emptyText: '暂无模型关系' }}
    columns={[
      { title: '左模型', dataIndex: 'fromModelName', key: 'fromModelName' },
      { title: '右模型', dataIndex: 'toModelName', key: 'toModelName' },
      { title: '关联类型', dataIndex: 'joinType', key: 'joinType' },
      {
        title: '关联条件',
        dataIndex: 'joinConditions',
        key: 'joinConditions',
        render: (conditions: any[]) =>
          (conditions || []).map((condition, index) => (
            <Tag key={index}>{formatJoinCondition(condition)}</Tag>
          )),
      },
    ]}
  />
);

const SchemaPreviewTable = ({ models }: { models: any }) => {
  const entries = models && typeof models === 'object' ? Object.entries(models) : [];
  const dataSource = entries.map(([table, schema]: any) => ({
    table,
    name: schema?.name,
    bizName: schema?.bizName,
    description: schema?.description,
    columns: (schema?.semanticColumns || [])
      .map((column: any) => column.columnName || column.name)
      .join(', '),
  }));
  return (
    <Table
      size="small"
      pagination={false}
      rowKey="table"
      dataSource={dataSource}
      locale={{ emptyText: '暂无预览' }}
      columns={[
        { title: '表', dataIndex: 'table', key: 'table' },
        { title: '模型名称', dataIndex: 'name', key: 'name' },
        { title: 'bizName', dataIndex: 'bizName', key: 'bizName' },
        { title: '字段', dataIndex: 'columns', key: 'columns' },
      ]}
    />
  );
};

const renderMetadataView = (response: any) => {
  if (!response) {
    return null;
  }
  const entity = response.entity;
  const metadata = response.metadata;
  const models = response.models || metadata?.models || [];
  const metrics =
    response.metrics ||
    (metadata?.models || []).flatMap((model: any) => model.metrics || []);
  const dimensions =
    response.dimensions ||
    (metadata?.models || []).flatMap((model: any) => model.dimensions || []);
  const relations = response.relations || metadata?.relations || [];
  return (
    <Space direction="vertical" style={{ width: '100%' }}>
      {response.message && <Alert type={response.type === 'error' ? 'error' : 'info'} message={response.message} showIcon />}
      {entity === 'METRIC' ? (
        <MetricsTable metrics={metrics} />
      ) : entity === 'DIMENSION' ? (
        <DimensionsTable dimensions={dimensions} />
      ) : entity === 'MODEL_RELA' ? (
        <RelationsTable relations={relations} />
      ) : entity === 'SCHEMA_BUILD' ? (
        <SchemaPreviewTable models={response.models} />
      ) : (
        <>
          <ModelsTable models={models} />
          {!!relations?.length && (
            <>
              <b>模型关系</b>
              <RelationsTable relations={relations} />
            </>
          )}
        </>
      )}
    </Space>
  );
};

const DatasourceSemanticResult: React.FC<Props> = ({
  data,
  question,
  queryId,
  parseId,
  agentId,
  conversationId,
  chatMode,
  databaseId,
}) => {
  const [response, setResponse] = useState<any>(data?.response);
  const [submitting, setSubmitting] = useState(false);
  const [confirmError, setConfirmError] = useState<string>('');

  useEffect(() => {
    setResponse(data?.response);
    setConfirmError('');
  }, [data]);

  const submitConfirmation = async (confirmed: boolean) => {
    if (!response?.token) {
      return;
    }
    setSubmitting(true);
    setConfirmError('');
    try {
      const res: any = await chatExecute(
        question,
        conversationId || 0,
        { id: parseId, queryId } as any,
        agentId,
        false,
        {
          chatMode,
          databaseId: databaseId || response.databaseId,
          confirmationToken: response.token,
          confirmed,
        },
      );
      if (res?.code === 200 && res?.data) {
        setResponse(res.data.response);
      } else {
        setConfirmError(res?.msg || '操作失败，请重试');
      }
    } catch (e: any) {
      setConfirmError(e?.message || '操作失败，请重试');
    } finally {
      setSubmitting(false);
    }
  };

  if (!response) {
    return null;
  }

  if (response.type === 'error') {
    return <Alert type="error" showIcon message={response.message || '操作失败'} />;
  }

  if (response.type === 'cancelled') {
    return <Alert type="info" showIcon message={response.message || '已取消操作'} />;
  }

  if (response.type === 'confirmation') {
    const proposed = response.proposedChange || {};
    return (
      <Card
        size="small"
        title={`待确认操作：${ACTION_LABEL[response.action] || response.action} ${
          ENTITY_LABEL[response.entity] || response.entity
        }`}
      >
        <Space direction="vertical" style={{ width: '100%' }}>
          <Alert type="warning" showIcon message={proposed.summary || response.message} />
          {proposed.before && (
            <div>
              <b>变更前</b>
              <pre style={{ maxHeight: 180, overflow: 'auto' }}>
                {JSON.stringify(proposed.before, null, 2)}
              </pre>
            </div>
          )}
          <div>
            <b>变更内容</b>
            <pre style={{ maxHeight: 220, overflow: 'auto' }}>
              {JSON.stringify(proposed.changes || {}, null, 2)}
            </pre>
          </div>
          {confirmError && <Alert type="error" showIcon message={confirmError} />}
          <Space>
            <Button
              type="primary"
              loading={submitting}
              onClick={() => submitConfirmation(true)}
            >
              确认执行
            </Button>
            <Button disabled={submitting} onClick={() => submitConfirmation(false)}>
              取消
            </Button>
          </Space>
        </Space>
      </Card>
    );
  }

  if (response.type === 'result') {
    return (
      <Space direction="vertical" style={{ width: '100%' }}>
        <Alert type="success" showIcon message={response.message || '操作已执行'} />
        {response.metadata &&
          renderMetadataView({
            ...response,
            entity:
              response.entity === 'METRIC' || response.entity === 'DIMENSION' ||
              response.entity === 'MODEL_RELA'
                ? response.entity
                : 'MODEL',
          })}
      </Space>
    );
  }

  if (response.type === 'schema_preview') {
    return renderMetadataView(response);
  }

  if (response.type === 'metadata') {
    return renderMetadataView(response);
  }

  if (response.metadata) {
    return renderMetadataView(response);
  }

  return <Alert type="info" showIcon message={response.message || JSON.stringify(response)} />;
};

export default DatasourceSemanticResult;
