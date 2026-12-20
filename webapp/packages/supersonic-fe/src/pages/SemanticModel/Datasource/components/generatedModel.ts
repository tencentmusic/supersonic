import { EnumDataSourceType } from '../constants';

export type GeneratedSemanticColumn = {
  columnName: string;
  dataType?: string;
  comment?: string;
  filedType?: string;
  agg?: string;
  name?: string;
  expr?: string;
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
  agg?: string;
  expr?: string;
  checked: boolean;
};

type FieldTypeMapping = {
  type: EnumDataSourceType;
  apiName: string;
};

const FIELD_TYPE_MAPPING: FieldTypeMapping[] = [
  { apiName: 'primary_key', type: EnumDataSourceType.PRIMARY },
  { apiName: 'foreign_key', type: EnumDataSourceType.FOREIGN },
  { apiName: 'partition_time', type: EnumDataSourceType.PARTITION_TIME },
  { apiName: 'time', type: EnumDataSourceType.TIME },
  { apiName: 'categorical', type: EnumDataSourceType.CATEGORICAL },
  { apiName: 'measure', type: EnumDataSourceType.MEASURES },
];

const DEFAULT_MAPPING: FieldTypeMapping =
  FIELD_TYPE_MAPPING.find((item) => item.apiName === 'categorical')!;

export const classifyFieldType = (fieldType?: string): FieldTypeMapping => {
  if (!fieldType) {
    return DEFAULT_MAPPING;
  }
  return FIELD_TYPE_MAPPING.find((item) => item.apiName === fieldType) || DEFAULT_MAPPING;
};

export const toBackendFieldType = (type: EnumDataSourceType): string => {
  return (
    FIELD_TYPE_MAPPING.find((item) => item.type === type) || DEFAULT_MAPPING
  ).apiName;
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
      agg: mapping.type === EnumDataSourceType.MEASURES ? column.agg || 'SUM' : column.agg,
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
  const schemaMap = data as Record<string, GeneratedModelSchema>;
  return Object.keys(schemaMap)
    .map((tableKey) => ({ tableKey, schema: schemaMap[tableKey] }))
    .filter((item) => item.schema && item.schema.semanticColumns !== undefined);
};
