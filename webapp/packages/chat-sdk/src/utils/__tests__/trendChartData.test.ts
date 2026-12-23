/**
 * @jest-environment node
 */
import { buildTrendChartData } from '../trendChartData';
import { ColumnType } from '../../common/type';

const metricColumn = (name: string, bizName: string): ColumnType => ({
  authorized: true,
  name,
  nameEn: bizName,
  bizName,
  showType: 'NUMBER',
  type: 'BIGINT',
  dataFormatType: '',
  dataFormat: { decimalPlaces: 0, needMultiply100: false },
});

// issue #36 实测形态：3 行 会话日期→会话数 = 12-17:3、12-21:8、12-22:16，
// 时间维度列（type=time）被同时标记为类目（showType=CATEGORY）
const issue36Rows = [
  { session_created_day: '2026-12-17', session_count: 3 },
  { session_created_day: '2026-12-21', session_count: 8 },
  { session_created_day: '2026-12-22', session_count: 16 },
];

const countMetric = metricColumn('会话数', 'session_count');

describe('buildTrendChartData', () => {
  test('单一时间维度+单指标（时间列被误标为 CATEGORY）：X 轴=按行的日期值，单条指标系列，不透视', () => {
    const { xData, series, showLegend } = buildTrendChartData({
      resultList: issue36Rows,
      dateColumnName: 'session_created_day',
      // 历史 bug 形态：日期列同时被当作类目列传入
      categoryColumnName: 'session_created_day',
      metricFields: [countMetric],
    });

    expect(xData).toEqual(['12-17', '12-21', '12-22']);
    expect(series).toHaveLength(1);
    expect(series[0].name).toBe('会话数');
    expect(series[0].data).toEqual([3, 8, 16]);
    expect(showLegend).toBe(false);
  });

  test('单一时间维度+单指标（时间列未标 CATEGORY）：结果一致', () => {
    const { xData, series, showLegend } = buildTrendChartData({
      resultList: issue36Rows,
      dateColumnName: 'session_created_day',
      categoryColumnName: '',
      metricFields: [countMetric],
    });

    expect(xData).toEqual(['12-17', '12-21', '12-22']);
    expect(series).toHaveLength(1);
    expect(series[0].name).toBe('会话数');
    expect(series[0].data).toEqual([3, 8, 16]);
    expect(showLegend).toBe(false);
  });

  test('单一时间维度+多指标：X 轴=日期，每指标一条系列', () => {
    const rows = [
      { session_created_day: '2026-12-21', session_count: 8, message_count: 21 },
      { session_created_day: '2026-12-22', session_count: 16, message_count: 35 },
    ];
    const { xData, series, showLegend } = buildTrendChartData({
      resultList: rows,
      dateColumnName: 'session_created_day',
      categoryColumnName: '',
      metricFields: [countMetric, metricColumn('消息数', 'message_count')],
    });

    expect(xData).toEqual(['12-21', '12-22']);
    expect(series).toHaveLength(2);
    expect(series[0].name).toBe('会话数');
    expect(series[0].data).toEqual([8, 16]);
    expect(series[1].name).toBe('消息数');
    expect(series[1].data).toEqual([21, 35]);
    expect(showLegend).toBe(false);
  });

  test('时间维度+真实类目维度：保留类目值→系列透视（原有多系列行为）', () => {
    const rows = [
      { session_created_day: '2026-12-21', channel: '渠道A', session_count: 5 },
      { session_created_day: '2026-12-21', channel: '渠道B', session_count: 2 },
      { session_created_day: '2026-12-22', channel: '渠道A', session_count: 7 },
      { session_created_day: '2026-12-22', channel: '渠道B', session_count: 9 },
    ];
    const { xData, series, showLegend } = buildTrendChartData({
      resultList: rows,
      dateColumnName: 'session_created_day',
      categoryColumnName: 'channel',
      metricFields: [countMetric],
    });

    expect(xData).toEqual(['12-21', '12-22']);
    expect(series.map(item => item.name)).toEqual(['渠道B', '渠道A']);
    expect(series[0].data).toEqual([2, 9]);
    expect(series[1].data).toEqual([5, 7]);
    expect(showLegend).toBe(true);
  });

  test('类目维度+多指标：保留原行为，按类目值出系列且取第一个指标，不按指标出系列', () => {
    const rows = [
      { session_created_day: '2026-12-21', channel: '渠道A', session_count: 5, message_count: 20 },
      { session_created_day: '2026-12-22', channel: '渠道A', session_count: 7, message_count: 30 },
    ];
    const { xData, series, showLegend } = buildTrendChartData({
      resultList: rows,
      dateColumnName: 'session_created_day',
      categoryColumnName: 'channel',
      metricFields: [countMetric, metricColumn('消息数', 'message_count')],
    });

    expect(xData).toEqual(['12-21', '12-22']);
    expect(series.map(item => item.name)).toEqual(['渠道A']);
    expect(series[0].data).toEqual([5, 7]);
    expect(showLegend).toBe(true);
  });

  test('单指标且时间列名含 date：保留原有缺日期补零行为', () => {
    const rows = [
      { session_date: '2026-12-01', session_count: 1 },
      { session_date: '2026-12-03', session_count: 2 },
    ];
    const { xData, series } = buildTrendChartData({
      resultList: rows,
      dateColumnName: 'session_date',
      categoryColumnName: '',
      metricFields: [countMetric],
    });

    expect(xData).toEqual(['12-01', '12-02', '12-03']);
    expect(series[0].data).toEqual([1, 0, 2]);
  });

  test('多指标且时间列名含 date：维持多指标图不补零的历史行为', () => {
    const rows = [
      { session_date: '2026-12-01', session_count: 1, message_count: 2 },
      { session_date: '2026-12-03', session_count: 3, message_count: 4 },
    ];
    const { xData, series } = buildTrendChartData({
      resultList: rows,
      dateColumnName: 'session_date',
      categoryColumnName: '',
      metricFields: [countMetric, metricColumn('消息数', 'message_count')],
    });

    expect(xData).toEqual(['12-01', '12-03']);
    expect(series[0].data).toEqual([1, 3]);
    expect(series[1].data).toEqual([2, 4]);
  });

  test('percent 指标 needMultiply100：行模式下按 100 倍率换算', () => {
    const percentMetric: ColumnType = {
      ...countMetric,
      name: '转化率',
      dataFormatType: 'percent',
      dataFormat: { decimalPlaces: 2, needMultiply100: true },
    };
    const rows = [
      { session_created_day: '2026-12-21', session_count: 0.5 },
      { session_created_day: '2026-12-22', session_count: 0.75 },
    ];
    const { series } = buildTrendChartData({
      resultList: rows,
      dateColumnName: 'session_created_day',
      categoryColumnName: '',
      metricFields: [percentMetric],
    });

    expect(series[0].data).toEqual([50, 75]);
  });
});
