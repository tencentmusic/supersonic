import React from 'react';
import { render } from '@testing-library/react';
import { getTipNode } from '../ParseTipUtils';

/**
 * Issue #30: 跨模型数据集的同名维度（如「用户ID」(bizName=user_id) 在「会话」与「消息」
 * 两个模型中各存在一个）被 Schema 映射全量召回后，解析卡「下钻维度」重复展示。
 */
const buildParseInfo = (
  dimensions: any[],
  metrics: any[] = [],
  queryMode = 'LLM_S2SQL',
  queryType = 'AGGREGATE',
) => ({
  dataSet: { name: 'winbuddy' },
  dimensions,
  metrics,
  queryMode,
  queryType,
});

describe('ParseTipUtils getTipNode drill-down dimension dedupe', () => {
  const crossModelDuplicateDimensions = [
    { type: 'DIMENSION', name: '用户ID', bizName: 'user_id', model: 14 },
    { type: 'DIMENSION', name: '用户ID', bizName: 'user_id', model: 15 },
    { type: 'DIMENSION', name: '会话日期', bizName: 'session_date', model: 14 },
  ];

  it('同名跨模型维度在下钻维度中只展示一次', () => {
    const { container } = render(
      <div>{getTipNode({ parseInfo: buildParseInfo(crossModelDuplicateDimensions) })}</div>,
    );
    const text = container.textContent ?? '';
    expect(text).toContain('下钻维度：');
    expect(text).toContain('用户ID、会话日期');
    expect(text).not.toMatch(/用户ID.*用户ID/);
  });

  it('名称互不相同的维度不受去重影响，保持原顺序', () => {
    const dimensions = [
      { type: 'DIMENSION', name: '会话日期', bizName: 'session_date', model: 14 },
      { type: 'DIMENSION', name: '用户ID', bizName: 'user_id', model: 14 },
    ];
    const { container } = render(
      <div>{getTipNode({ parseInfo: buildParseInfo(dimensions) })}</div>,
    );
    expect(container.textContent).toContain('下钻维度：会话日期、用户ID');
  });

  it('TAG_DETAIL 查询字段同样按名称去重', () => {
    const metrics = [
      { name: '消息数', bizName: 'msg_count', type: 'METRIC' },
      { name: '消息数', bizName: 'msg_count', type: 'METRIC' },
    ];
    const { container } = render(
      <div>
        {getTipNode({
          parseInfo: buildParseInfo(crossModelDuplicateDimensions, metrics, 'TAG_DETAIL', 'DETAIL'),
        })}
      </div>,
    );
    const text = container.textContent ?? '';
    expect(text).toContain('查询字段：');
    // 去重后前两个坑位是「用户ID、会话日期」而非重复的「用户ID、用户ID」
    expect(text).toContain('用户ID、会话日期');
    expect(text).not.toMatch(/用户ID.*用户ID/);
    expect(text).not.toMatch(/消息数.*消息数/);
  });

  it('dimensions 缺失时不报错', () => {
    const { container } = render(
      <div>
        {getTipNode({
          parseInfo: { dataSet: { name: 'winbuddy' }, queryMode: 'LLM_S2SQL' },
        })}
      </div>,
    );
    expect(container.textContent).toContain('数据集：');
  });
});
