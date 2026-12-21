import { Button, Input, message, Modal, Select, Space, Table, Tooltip, Typography } from 'antd';
import React, { useEffect, useMemo, useState } from 'react';
import {
  deleteSyncedTableSchema,
  getCatalogs,
  getDbNames,
  getSyncedTableSchemaDetail,
  getSyncedTableSchemas,
  getTables,
  syncDatasourceTableSchema,
} from '../../service';
import moment from 'moment';

type Props = {
  open: boolean;
  databaseId: number;
  databaseName?: string;
  username?: string;
  onCancel: () => void;
};

// 默认选库规则：用户名同名库（忽略大小写）> 第一个非系统库 > 列表第一个 > 空
export const pickDefaultDb = (names: string[], username?: string): string => {
  if (!names || !names.length) {
    return '';
  }
  const uname = (username || '').trim().toLowerCase();
  if (uname) {
    const matched = names.find((name) => name && name.trim().toLowerCase() === uname);
    if (matched) {
      return matched;
    }
  }
  const usable = names.filter((name) => name && name.trim().toUpperCase() !== 'INFORMATION_SCHEMA');
  return usable.length ? usable[0] : names[0];
};

const SyncTableSchemaModal: React.FC<Props> = ({
  open,
  databaseId,
  databaseName,
  username,
  onCancel,
}) => {
  const [catalogs, setCatalogs] = useState<string[]>([]);
  const [catalog, setCatalog] = useState<string>('');
  const [dbs, setDbs] = useState<string[]>([]);
  const [db, setDb] = useState<string>('');
  const [tables, setTables] = useState<string[]>([]);
  const [selectedTables, setSelectedTables] = useState<React.Key[]>([]);
  const [searchText, setSearchText] = useState<string>('');
  const [loadingTables, setLoadingTables] = useState<boolean>(false);
  const [syncing, setSyncing] = useState<boolean>(false);
  const [syncedList, setSyncedList] = useState<any[]>([]);
  const [detail, setDetail] = useState<any>(null);

  const loadSyncedList = async () => {
    const { code, data } = await getSyncedTableSchemas(databaseId);
    if (code === 200) {
      setSyncedList(data || []);
    }
  };

  const loadTables = async (nextCatalog: string, nextDb: string) => {
    if (!nextDb) {
      setTables([]);
      setSelectedTables([]);
      return;
    }
    setLoadingTables(true);
    try {
      const { code, data } = await getTables(databaseId, nextCatalog, nextDb);
      setTables(code === 200 && Array.isArray(data) ? data : []);
      setSelectedTables([]);
    } finally {
      setLoadingTables(false);
    }
  };

  const loadDbs = async (nextCatalog: string) => {
    const { code, data } = await getDbNames(databaseId, nextCatalog);
    const names: string[] = code === 200 && Array.isArray(data) ? data : [];
    setDbs(names);
    const nextDb = pickDefaultDb(names, username) || '';
    setDb(nextDb);
    await loadTables(nextCatalog, nextDb);
  };

  const loadCatalogs = async () => {
    const { code, data } = await getCatalogs(databaseId);
    const names: string[] = code === 200 && Array.isArray(data) ? data : [];
    setCatalogs(names);
    const nextCatalog = names.length ? names[0] : '';
    setCatalog(nextCatalog);
    await loadDbs(nextCatalog);
  };

  useEffect(() => {
    if (open && databaseId) {
      setSearchText('');
      loadCatalogs();
      loadSyncedList();
    }
  }, [open, databaseId]);

  const filteredTables = useMemo(
    () =>
      tables
        .filter((table) => table.toLowerCase().includes(searchText.trim().toLowerCase()))
        .map((table) => ({ name: table })),
    [tables, searchText],
  );

  const submitSync = async () => {
    if (!selectedTables.length) {
      message.warning('请至少选择一张表');
      return;
    }
    setSyncing(true);
    try {
      const { code, msg } = await syncDatasourceTableSchema({
        databaseId,
        catalog,
        db,
        tables: selectedTables.map(String),
      });
      if (code === 200) {
        message.success(`同步成功，共 ${selectedTables.length} 张表`);
        setSelectedTables([]);
        loadSyncedList();
      } else {
        message.error(msg || '同步失败');
      }
    } finally {
      setSyncing(false);
    }
  };

  const openDetail = async (record: any) => {
    const { code, data, msg } = await getSyncedTableSchemaDetail(record.id);
    if (code === 200) {
      setDetail(data);
    } else {
      message.error(msg);
    }
  };

  const removeSynced = async (record: any) => {
    const { code, msg } = await deleteSyncedTableSchema(record.id);
    if (code === 200) {
      message.success('已删除');
      loadSyncedList();
    } else {
      message.error(msg);
    }
  };

  const tableColumns: any[] = [
    { dataIndex: 'name', title: '表名' },
  ];

  const syncedColumns: any[] = [
    { dataIndex: 'tableName', title: '表名' },
    {
      dataIndex: 'db',
      title: '库',
      render: (value: string, record: any) => (value ? `${value}` : record.catalog || '-'),
    },
    { dataIndex: 'columnCount', title: '列数', width: 80 },
    {
      dataIndex: 'syncedAt',
      title: '同步时间',
      width: 180,
      render: (value: any) => (value ? moment(value).format('YYYY-MM-DD HH:mm:ss') : '-'),
    },
    {
      title: '操作',
      width: 140,
      render: (_: any, record: any) => (
        <Space>
          <a onClick={() => openDetail(record)}>查看列</a>
          <a onClick={() => removeSynced(record)}>删除</a>
        </Space>
      ),
    },
  ];

  const columnDefs: any[] = [
    { dataIndex: 'columnName', title: '列名' },
    { dataIndex: 'dataType', title: '数据类型' },
    { dataIndex: 'fieldType', title: '字段类型' },
    { dataIndex: 'comment', title: '注释' },
  ];

  return (
    <Modal
      open={open}
      title={`同步表结构${databaseName ? ` - ${databaseName}` : ''}`}
      onCancel={onCancel}
      footer={null}
      width={960}
      destroyOnClose
    >
      <Space style={{ marginBottom: 12 }} wrap>
        <Tooltip title="Catalog 是 JDBC 命名空间（catalog → schema → table）的最上层，如 Trino/Presto/StarRocks 的 catalog；Postgres/MySQL 等数据源不返回 Catalog，属正常现象，不影响同步">
          <span>Catalog：</span>
        </Tooltip>
        <Select
          style={{ width: 180 }}
          value={catalog || undefined}
          placeholder="选择 catalog"
          showSearch
          optionFilterProp="label"
          notFoundContent={catalogs.length ? '无匹配的 Catalog' : '该数据源无 Catalog'}
          options={catalogs.map((item) => ({ label: item, value: item }))}
          onChange={async (value) => {
            setCatalog(value);
            await loadDbs(value);
          }}
        />
        <span>库：</span>
        <Select
          style={{ width: 200 }}
          value={db || undefined}
          placeholder="选择库"
          showSearch
          optionFilterProp="label"
          notFoundContent="无匹配的库"
          options={dbs.map((item) => ({ label: item, value: item }))}
          onChange={async (value) => {
            setDb(value);
            await loadTables(catalog, value);
          }}
        />
        <Input.Search
          allowClear
          style={{ width: 220 }}
          placeholder="搜索表名"
          value={searchText}
          onChange={(event) => setSearchText(event.target.value)}
        />
      </Space>
      <Table
        rowKey="name"
        size="small"
        loading={loadingTables}
        pagination={{ pageSize: 8, showTotal: (total) => `共 ${total} 张表` }}
        columns={tableColumns}
        dataSource={filteredTables}
        rowSelection={{
          selectedRowKeys: selectedTables,
          onChange: (keys) => setSelectedTables(keys),
        }}
        footer={() => (
          <Space>
            <Button type="primary" loading={syncing} onClick={submitSync}>
              同步所选表（{selectedTables.length}）
            </Button>
            <Typography.Text type="secondary">
              重复同步会覆盖为最新列结构；未同步的表在 MCP 中不可见
            </Typography.Text>
          </Space>
        )}
      />
      <div style={{ marginTop: 20 }}>
        <Typography.Title level={5}>已同步表结构</Typography.Title>
        <Table
          rowKey="id"
          size="small"
          pagination={false}
          columns={syncedColumns}
          dataSource={syncedList}
        />
      </div>
      <Modal
        open={!!detail}
        title={detail ? `${detail.db || ''}.${detail.tableName}` : ''}
        footer={null}
        onCancel={() => setDetail(null)}
        width={720}
      >
        <Table
          rowKey="columnName"
          size="small"
          pagination={false}
          columns={columnDefs}
          dataSource={detail?.columns || []}
        />
      </Modal>
    </Modal>
  );
};

export default SyncTableSchemaModal;
