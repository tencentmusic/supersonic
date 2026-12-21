import request from 'umi-request';

const BASE = process.env.API_BASE_URL;

export function listMcpTokens(): Promise<any> {
  return request(`${BASE}mcpToken/list`, { method: 'GET' });
}

export function createMcpToken(data: any): Promise<any> {
  return request(`${BASE}mcpToken/create`, { method: 'POST', data });
}

export function updateMcpToken(data: any): Promise<any> {
  return request(`${BASE}mcpToken/update`, { method: 'PUT', data });
}

export function revealMcpToken(id: number): Promise<any> {
  return request(`${BASE}mcpToken/${id}/token`, { method: 'GET' });
}

export function rotateMcpToken(id: number): Promise<any> {
  return request(`${BASE}mcpToken/${id}/rotate`, { method: 'POST' });
}

export function deleteMcpToken(id: number): Promise<any> {
  return request(`${BASE}mcpToken/${id}`, { method: 'DELETE' });
}

export function getMcpDatasourceList(): Promise<any> {
  return request(`${BASE}database/getDatabaseList`, { method: 'GET' });
}

export function getMcpDatasourceMetadata(databaseId: number): Promise<any> {
  return request(`${BASE}datasourceMetadata/${databaseId}`, { method: 'GET' });
}
