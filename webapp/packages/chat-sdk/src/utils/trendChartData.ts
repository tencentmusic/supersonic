import moment, { Moment } from 'moment';
import { isArray } from 'lodash';
import { THEME_COLOR_LIST } from '../common/constants';
import { ColumnType } from '../common/type';

/**
 * 图表数据变换（无 DOM 依赖，可被 Node 环境单测直接导入）。
 */

export const groupByColumn = (data: any[], column: string) => {
  return data.reduce((result, item) => {
    const resultData = { ...result };
    const key = item[column];
    if (!resultData[key]) {
      resultData[key] = [];
    }
    resultData[key].push(item);
    return resultData;
  }, {});
};

// 获取任意两个日期中的所有日期
export function enumerateDaysBetweenDates(startDate: Moment, endDate: Moment, dateType?: any) {
  let daysList: any[] = [];
  const day = endDate.diff(startDate, dateType || 'days');
  const format = dateType === 'months' ? 'YYYY-MM' : 'YYYY-MM-DD';
  daysList.push(startDate.format(format));
  for (let i = 1; i <= day; i++) {
    daysList.push(startDate.add(1, dateType || 'days').format(format));
  }
  return daysList;
}

export const normalizeTrendData = (
  resultList: any[],
  dateColumnName: string,
  valueColumnName: string,
  startDate: string,
  endDate: string,
  dateType?: string
) => {
  const dateList = enumerateDaysBetweenDates(moment(startDate), moment(endDate), dateType);
  const result = dateList.map(date => {
    const item = resultList.find(
      result =>
        moment(result[dateColumnName]).format(dateType === 'months' ? 'YYYY-MM' : 'YYYY-MM-DD') ===
        date
    );
    return {
      ...(item || {}),
      [dateColumnName]: date,
      [valueColumnName]: item ? item[valueColumnName] : 0,
    };
  });
  return result;
};

export const getMinMaxDate = (resultList: any[], dateColumnName: string) => {
  const dateList = resultList.map(item => moment(item[dateColumnName]));
  return [moment.min(dateList).format('YYYY-MM-DD'), moment.max(dateList).format('YYYY-MM-DD')];
};

export type TrendChartSeries = {
  type: string;
  name: string;
  symbol: string;
  showSymbol: boolean;
  smooth: boolean;
  data: any[];
  color?: string;
};

/**
 * 把「时间维度 + 指标」的聚合查询结果变换为趋势图（ECharts）的 X 轴类目与系列。
 *
 * - 时间维度值始终按行展开为 X 轴类目，绝不把维度值透视成系列；
 *   时间维度列即使被同时标记为类目（showType=CATEGORY，issue #36 的数据形态）也按时间维度处理；
 * - 无真实类目维度时：每个指标一条系列（单指标一条线/一组柱，多指标每指标一条）；
 * - 有真实类目维度（类目列 !== 时间列）时：保留原有行为，类目维度值透视成多条系列。
 *
 * 单指标且时间列名含 date/month 时保留原有缺日期补零行为；多指标路径维持不填补的历史行为。
 */
export const buildTrendChartData = ({
  resultList,
  dateColumnName,
  categoryColumnName,
  metricFields,
  chartType = 'line',
}: {
  resultList: any[];
  dateColumnName: string;
  categoryColumnName: string;
  metricFields: ColumnType[];
  chartType?: string;
}): {
  xData: any[];
  series: TrendChartSeries[];
  showLegend: boolean;
} => {
  // 类目列与时间列是同一列（时间维度被误标为 CATEGORY）时按无类目处理，不做维度值→系列透视
  const effectiveCategoryColumnName =
    categoryColumnName && categoryColumnName !== dateColumnName ? categoryColumnName : '';

  const dataSource = resultList.map((item: any) => ({
    ...item,
    [dateColumnName]: isArray(item[dateColumnName])
      ? moment(item[dateColumnName].join('')).format('MM-DD')
      : item[dateColumnName],
  }));

  const formatXValue = (item: any) => {
    const date = isArray(item[dateColumnName])
      ? item[dateColumnName].join('-')
      : `${item[dateColumnName]}`;
    return date.length === 10 ? moment(date).format('MM-DD') : date;
  };

  const toSeriesData = (metricField: ColumnType, rows: any[]) =>
    rows.map((item: any) => {
      const value = item[metricField.bizName];
      return (metricField.dataFormatType === 'percent' ||
        metricField.dataFormatType === 'decimal') &&
        metricField.dataFormat?.needMultiply100
        ? value * 100
        : value;
    });

  if (!effectiveCategoryColumnName) {
    const valueColumnName = metricFields[0]?.bizName;
    const [startDate, endDate] = getMinMaxDate(dataSource, dateColumnName);
    const rows =
      metricFields.length === 1 &&
      startDate &&
      endDate &&
      (dateColumnName.includes('date') || dateColumnName.includes('month'))
        ? normalizeTrendData(
            dataSource,
            dateColumnName,
            valueColumnName,
            startDate,
            endDate,
            dateColumnName.includes('month') ? 'months' : 'days'
          )
        : dataSource;
    const xData = rows.map(formatXValue);
    const series = metricFields.map((metricField, index) => ({
      type: chartType,
      name: metricField.name,
      symbol: 'circle',
      showSymbol: rows.length === 1,
      smooth: true,
      data: toSeriesData(metricField, rows),
      color: THEME_COLOR_LIST[index],
    }));
    return { xData, series, showLegend: false };
  }

  const valueColumnName = metricFields[0]?.bizName;
  const groupDataValue = groupByColumn(dataSource, effectiveCategoryColumnName);
  const [startDate, endDate] = getMinMaxDate(dataSource, dateColumnName);
  const groupData = Object.keys(groupDataValue).reduce((result: any, key) => {
    result[key] =
      startDate &&
      endDate &&
      (dateColumnName.includes('date') || dateColumnName.includes('month'))
        ? normalizeTrendData(
            groupDataValue[key],
            dateColumnName,
            valueColumnName,
            startDate,
            endDate,
            dateColumnName.includes('month') ? 'months' : 'days'
          )
        : groupDataValue[key];
    return result;
  }, {});

  const sortedGroupKeys = Object.keys(groupData).sort((a, b) => {
    return (
      groupData[b][groupData[b].length - 1][valueColumnName] -
      groupData[a][groupData[a].length - 1][valueColumnName]
    );
  });

  const xData = groupData[sortedGroupKeys[0]]?.map(formatXValue) || [];
  const series = sortedGroupKeys.slice(0, 20).map((category, index) => ({
    type: chartType,
    name: category,
    symbol: 'circle',
    showSymbol: groupData[category].length === 1,
    smooth: true,
    data: toSeriesData(metricFields[0], groupData[category]),
    color: THEME_COLOR_LIST[index],
  }));
  return { xData, series, showLegend: true };
};
