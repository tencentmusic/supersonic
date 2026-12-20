import { EnumDataSourceType, EnumModelDataType } from '../constants';

export type GeneratedSemanticColumn = {
  columnName: string;
  dataType?: string;
  comment?: string;
  filedType?: string;
  agg?: string;
  name?: string;
  expr?: string;
  unit?: string;
};

export type GeneratedModelSchema = {
  name?: string;
  bizName?: string;
  description?: string;
  semanticColumns?: GeneratedSemanticColumn[];
};

export type GeneratedFieldItem = {
  fieldName: string;
  dataType: string;
  name: string;
  comment?: string;
  type: EnumDataSourceType;
  classType: EnumModelDataType;
  agg?: string;
  expr?: string;
  checked: boolean;
};

type FieldTypeMapping = {
  type: EnumDataSourceType;
  classType: EnumModelDataType;
};

const FIELD_TYPE_MAPPING: Record<string, FieldTypeMapping> = {
  primary_key: {
    type: EnumDataSourceType.PRIMARY,
    classType: EnumModelDataType.DIMENSION,
  },
  foreign_key: {
    type: EnumDataSourceType.FOREIGN,
    classType: EnumModelDataType.DIMENSION,
  },
  partition_time: {
    type: EnumDataSourceType.PARTITION_TIME,
    classType: EnumModelDataType.DIMENSION,
  },
  time: {
    type: EnumDataSourceType.TIME,
    classType: EnumModelDataType.DIMENSION,
  },
  categorical: {
    type: EnumDataSourceType.CATEGORICAL,
    classType: EnumModelDataType.DIMENSION,
  },
  measure: {
    type: EnumDataSourceType.MEASURES,
    classType: EnumModelDataType.MEASURES,
  },
};

const DEFAULT_MAPPING: FieldTypeMapping = {
  type: EnumDataSourceType.CATEGORICAL,
  classType: EnumModelDataType.DIMENSION,
};

export const classifyFieldType = (fieldType?: string): FieldTypeMapping => {
  if (!fieldType) {
    return DEFAULT_MAPPING;
  }
  return FIELD_TYPE_MAPPING[fieldType] || DEFAULT_MAPPING;
};

export const toBackendFieldType = (type: EnumDataSourceType): string => {
  switch (type) {
    case EnumDataSourceType.PRIMARY:
      return 'primary_key';
    case EnumDataSourceType.FOREIGN:
      return 'foreign_key';
    case EnumDataSourceType.PARTITION_TIME:
      return 'partition_time';
    case EnumDataSourceType.TIME:
      return 'time';
    case EnumDataSourceType.MEASURES:
      return 'measure';
    case EnumDataSourceType.CATEGORICAL:
    default:
      return 'categorical';
  }
};

export const toFieldItems = (columns: GeneratedSemanticColumn[] = []): GeneratedFieldItem[] => {
  return columns.map((column) => {
    const mapping = classifyFieldType(column.filedType);
    return {
      fieldName: column.columnName || '',
      dataType: column.dataType || '',
      name: column.name || column.columnName || '',
      comment: column.comment,
      type: mapping.type,
      classType: mapping.classType,
      agg: column.agg,
      expr: column.expr || column.columnName,
      checked: true,
    };
  });
};

export const normalizeGeneratedSchemaMap = (
  data: unknown,
): Array<{ tableKey: string; schema: GeneratedModelSchema }> => {
  if (!data || typeof data !== 'object') {
    return [];
  }
  return Object.keys(data as Record<string, GeneratedModelSchema>)
    .map((tableKey) => ({
      tableKey,
      schema: (data as Record<string, GeneratedModelSchema>)[tableKey] || {},
    }))
    .filter((item) => item.schema && item.schema.semanticColumns !== undefined);
};
