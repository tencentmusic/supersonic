#!/usr/bin/env python3
"""Stdio MCP server exposing Supersonic Headless BI semantic metadata management.

Environment variables:
  SUPERSONIC_BASE_URL   Base URL of the Supersonic standalone service (default http://localhost:9080)
  SUPERSONIC_JWT_SECRET JWT signing secret matching s2.authentication.token.appSecret (appKey supersonic)
  SUPERSONIC_TOKEN      Optional pre-issued bearer token; overrides JWT generation
  SUPERSONIC_USER       User name used for generated token (default admin)
"""

import base64
import hashlib
import hmac
import json
import os
import sys
import time
import urllib.error
import urllib.request

BASE_URL = os.environ.get("SUPERSONIC_BASE_URL", "http://localhost:9080").rstrip("/")
PREFIX = "/api/semantic/datasourceMetadata"
SERVER_NAME = "semantic-modeling-assistant"
INSTRUCTIONS = (
    "Headless BI 语义建模助手：查看数据源下的模型、指标、维度与模型关系，"
    "预览并创建模型，维护指标/维度/模型关系。所有操作只影响指定数据源。"
)


def log(*args):
    print(*args, file=sys.stderr, flush=True)


def b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def make_token() -> str:
    token = os.environ.get("SUPERSONIC_TOKEN")
    if token:
        return token
    secret = os.environ.get("SUPERSONIC_JWT_SECRET", "")
    if not secret:
        return ""
    user = os.environ.get("SUPERSONIC_USER", "admin")
    now_ms = int(time.time() * 1000)
    header = {"alg": "HS512", "typ": "JWT"}
    claims = {
        "token_user_id": 1,
        "token_user_name": user,
        "token_user_password": "",
        "token_user_email": "admin@email",
        "token_user_display_name": user,
        "token_create_time": now_ms,
        "token_is_admin": 1,
        "sub": user,
        "exp": int(time.time()) + 12 * 3600,
    }
    signing_input = b64url(json.dumps(header, separators=(",", ":")).encode()) + "." + b64url(
        json.dumps(claims, separators=(",", ":")).encode()
    )
    sig = hmac.new(secret.encode("utf-8"), signing_input.encode("ascii"), hashlib.sha512).digest()
    return signing_input + "." + b64url(sig)


def request_json(method: str, path: str, body=None):
    url = BASE_URL + PREFIX + path
    data = None
    headers = {"Accept": "application/json"}
    token = make_token()
    if token:
        headers["Authorization"] = "Bearer " + token
    if body is not None:
        data = json.dumps(body, ensure_ascii=False).encode("utf-8")
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=60) as resp:
            raw = resp.read().decode("utf-8")
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", errors="replace")
        try:
            parsed = json.loads(raw)
            msg = parsed.get("msg") if isinstance(parsed, dict) else raw
        except Exception:
            msg = raw
        raise RuntimeError(f"HTTP {e.code}: {msg}")
    except Exception as e:
        raise RuntimeError(f"请求 Headless BI 失败: {e}")
    if not raw:
        return None
    parsed = json.loads(raw)
    if isinstance(parsed, dict) and "code" in parsed and "data" in parsed:
        if parsed.get("code") != 200:
            raise RuntimeError(str(parsed.get("msg") or f"code={parsed.get('code')}"))
        return parsed.get("data")
    return parsed


def text_result(value, is_error=False):
    if isinstance(value, (dict, list)):
        text = json.dumps(value, ensure_ascii=False, indent=2)
    else:
        text = "" if value is None else str(value)
    result = {"content": [{"type": "text", "text": text}], "isError": is_error}
    if isinstance(value, dict) and not is_error:
        result["structuredContent"] = value
    return result


def match_text(obj, name, biz_name, keyword):
    needles = [n for n in (name, keyword) if isinstance(n, str) and n.strip()]
    if not needles:
        return True
    for needle in needles:
        lower = needle.lower()
        haystacks = [obj.get("name"), obj.get("bizName")]
        if any(h and h.lower() == lower for h in haystacks):
            return True
    for needle in needles:
        lower = needle.lower()
        haystacks = [obj.get("name"), obj.get("bizName"), obj.get("fromModelName"),
                     obj.get("toModelName")]
        if any(h and lower in str(h).lower() for h in haystacks):
            return True
    return False


def filter_metadata(metadata, entity, name=None, keyword=None, model_id=None):
    entity = (entity or "").strip().upper()
    if entity == "MODEL":
        models = metadata.get("models", [])
        if model_id is not None:
            models = [m for m in models if m.get("id") == model_id]
        models = [m for m in models if match_text(m, name, None, keyword)]
        return {"databaseId": metadata.get("databaseId"),
                "databaseName": metadata.get("databaseName"), "models": models}
    if entity == "METRIC":
        metrics = []
        for model in metadata.get("models", []):
            if model_id is not None and model.get("id") != model_id:
                continue
            for metric in model.get("metrics", []) or []:
                enriched = dict(metric)
                enriched.setdefault("modelName", model.get("name"))
                enriched.setdefault("modelBizName", model.get("bizName"))
                if match_text(enriched, name, None, keyword):
                    metrics.append(enriched)
        return {"databaseId": metadata.get("databaseId"),
                "databaseName": metadata.get("databaseName"), "metrics": metrics}
    if entity == "DIMENSION":
        dimensions = []
        for model in metadata.get("models", []):
            if model_id is not None and model.get("id") != model_id:
                continue
            for dimension in model.get("dimensions", []) or []:
                enriched = dict(dimension)
                enriched.setdefault("modelName", model.get("name"))
                enriched.setdefault("modelBizName", model.get("bizName"))
                if match_text(enriched, name, None, keyword):
                    dimensions.append(enriched)
        return {"databaseId": metadata.get("databaseId"),
                "databaseName": metadata.get("databaseName"), "dimensions": dimensions}
    if entity == "MODEL_RELA":
        relations = metadata.get("relations", [])
        relations = [r for r in relations if match_text(r, name, None, keyword)]
        return {"databaseId": metadata.get("databaseId"),
                "databaseName": metadata.get("databaseName"), "relations": relations}
    return metadata


def normalize_status(value):
    if isinstance(value, bool):
        return 1 if value else 2
    if isinstance(value, (int, float)):
        return int(value)
    s = str(value).strip()
    if s.upper() in ("ONLINE", "1", "上线", "发布", "启用"):
        return 1
    if s.upper() in ("OFFLINE", "2", "下线", "停用"):
        return 2
    return int(s)


def call_tool(name: str, args: dict):
    args = args or {}
    db = args.get("databaseId")
    if name == "list_datasources":
        return request_json("GET", "/databases")
    if name == "get_datasource_metadata":
        if db is None:
            raise ValueError("缺少参数 databaseId")
        metadata = request_json("GET", f"/{db}")
        return filter_metadata(metadata, args.get("entity"), args.get("name"),
                               args.get("keyword"), args.get("modelId"))
    if name == "preview_model_build":
        return request_json("POST", f"/{db}/modelBuild/preview", args.get("payload") or {})
    if name == "create_model":
        return request_json("POST", f"/{db}/model", args.get("payload") or {})
    if name == "update_model":
        mid = args.get("modelId")
        if mid is None:
            raise ValueError("缺少参数 modelId")
        return request_json("PUT", f"/{db}/model/{mid}", args.get("changes") or {})
    if name == "delete_model":
        return request_json("DELETE", f"/{db}/model/{args.get('modelId')}")
    if name == "update_model_status":
        return request_json("POST", f"/{db}/model/status",
                            {"modelIds": args.get("modelIds") or [],
                             "status": normalize_status(args.get("status"))})
    if name == "create_metric":
        return request_json("POST", f"/{db}/model/{args.get('modelId')}/metric",
                            args.get("payload") or {})
    if name == "update_metric":
        return request_json("PUT", f"/{db}/metric/{args.get('metricId')}",
                            args.get("changes") or {})
    if name == "delete_metric":
        return request_json("DELETE", f"/{db}/metric/{args.get('metricId')}")
    if name == "update_metric_status":
        return request_json("POST", f"/{db}/metric/status",
                            {"metricIds": args.get("metricIds") or [],
                             "status": normalize_status(args.get("status"))})
    if name == "create_dimension":
        return request_json("POST", f"/{db}/model/{args.get('modelId')}/dimension",
                            args.get("payload") or {})
    if name == "update_dimension":
        return request_json("PUT", f"/{db}/dimension/{args.get('dimensionId')}",
                            args.get("changes") or {})
    if name == "delete_dimension":
        return request_json("DELETE", f"/{db}/dimension/{args.get('dimensionId')}")
    if name == "update_dimension_status":
        return request_json("POST", f"/{db}/dimension/status",
                            {"dimensionIds": args.get("dimensionIds") or [],
                             "status": normalize_status(args.get("status"))})
    if name == "create_model_relation":
        return request_json("POST", f"/{db}/relation", args.get("payload") or {})
    if name == "update_model_relation":
        return request_json("PUT", f"/{db}/relation", args.get("payload") or {})
    if name == "delete_model_relation":
        return request_json("DELETE", f"/{db}/relation/{args.get('relationId')}")
    raise ValueError(f"未知工具: {name}")


def obj_schema(properties, required=None):
    return {
        "type": "object",
        "properties": properties,
        "required": required or [],
        "additionalProperties": True,
    }


DB_PROP = {"type": "integer", "description": "数据源/数据库连接 ID"}
PAYLOAD_PROP = {
    "type": "object",
    "description": "请求载荷，字段与 Headless BI 对应的模型/指标/维度/关系定义一致",
    "additionalProperties": True,
}
CHANGES_PROP = {
    "type": "object",
    "description": "需要更新的字段集合",
    "additionalProperties": True,
}

TOOLS = [
    {"name": "list_datasources", "description": "列出当前用户可访问的数据源（数据库连接）",
     "inputSchema": obj_schema({})},
    {"name": "get_datasource_metadata",
     "description": "查看数据源下的语义元数据：模型（含字段/指标/维度）、指标、维度或模型关系；可按名称/关键词过滤",
     "inputSchema": obj_schema({
         "databaseId": DB_PROP,
         "entity": {"type": "string", "enum": ["MODEL", "METRIC", "DIMENSION", "MODEL_RELA"],
                    "description": "可选，元数据类型"},
         "name": {"type": "string", "description": "可选，按名称或 bizName 过滤"},
         "keyword": {"type": "string", "description": "可选，模糊过滤关键词"},
         "modelId": {"type": "integer", "description": "可选，仅查看某个模型下的指标/维度"},
     }, ["databaseId"])},
    {"name": "preview_model_build",
     "description": "根据表或 SQL 预览自动生成的模型（不改数据库），支持 name/bizName/sql/table/tables/db",
     "inputSchema": obj_schema({"databaseId": DB_PROP, "payload": PAYLOAD_PROP},
                               ["databaseId", "payload"])},
    {"name": "create_model",
     "description": "创建模型：payload 可提供 name/bizName/description/domainId/sql/table/tables 或完整 modelDetail",
     "inputSchema": obj_schema({"databaseId": DB_PROP, "payload": PAYLOAD_PROP},
                               ["databaseId", "payload"])},
    {"name": "update_model",
     "description": "更新模型：changes 可包含 name/bizName/description/filterSql/modelDetail/fields/sql/table/status",
     "inputSchema": obj_schema({"databaseId": DB_PROP, "modelId": {"type": "integer"},
                                "changes": CHANGES_PROP},
                               ["databaseId", "modelId", "changes"])},
    {"name": "delete_model", "description": "删除模型（级联删除其下指标和维度）",
     "inputSchema": obj_schema({"databaseId": DB_PROP, "modelId": {"type": "integer"}},
                               ["databaseId", "modelId"])},
    {"name": "update_model_status", "description": "批量更新模型状态：status 支持 ONLINE/OFFLINE 或 1/2",
     "inputSchema": obj_schema({"databaseId": DB_PROP,
                                "modelIds": {"type": "array", "items": {"type": "integer"}},
                                "status": {"type": ["integer", "string"]}},
                               ["databaseId", "modelIds", "status"])},
    {"name": "create_metric",
     "description": "在指定模型下创建指标：payload 支持 name/bizName/description/expr/defaultAgg/agg、metricDefineType 及定义参数、alias/aliases",
     "inputSchema": obj_schema({"databaseId": DB_PROP, "modelId": {"type": "integer"},
                                "payload": PAYLOAD_PROP},
                               ["databaseId", "modelId", "payload"])},
    {"name": "update_metric", "description": "更新指标：changes 可包含 name/bizName/description/expr/defaultAgg/agg/alias 等",
     "inputSchema": obj_schema({"databaseId": DB_PROP, "metricId": {"type": "integer"},
                                "changes": CHANGES_PROP},
                               ["databaseId", "metricId", "changes"])},
    {"name": "delete_metric", "description": "删除指标",
     "inputSchema": obj_schema({"databaseId": DB_PROP, "metricId": {"type": "integer"}},
                               ["databaseId", "metricId"])},
    {"name": "update_metric_status", "description": "更新指标状态（ONLINE/OFFLINE 或 1/2）",
     "inputSchema": obj_schema({"databaseId": DB_PROP,
                                "metricIds": {"type": "array", "items": {"type": "integer"}},
                                "status": {"type": ["integer", "string"]}},
                               ["databaseId", "metricIds", "status"])},
    {"name": "create_dimension",
     "description": "在指定模型下创建维度：payload 支持 name/bizName/expr/type/semanticType/dataType/alias/dimValueMaps 等",
     "inputSchema": obj_schema({"databaseId": DB_PROP, "modelId": {"type": "integer"},
                                "payload": PAYLOAD_PROP},
                               ["databaseId", "modelId", "payload"])},
    {"name": "update_dimension", "description": "更新维度：changes 可包含 name/bizName/description/expr/type/semanticType/alias/dimValueMaps 等",
     "inputSchema": obj_schema({"databaseId": DB_PROP, "dimensionId": {"type": "integer"},
                                "changes": CHANGES_PROP},
                               ["databaseId", "dimensionId", "changes"])},
    {"name": "delete_dimension", "description": "删除维度",
     "inputSchema": obj_schema({"databaseId": DB_PROP, "dimensionId": {"type": "integer"}},
                               ["databaseId", "dimensionId"])},
    {"name": "update_dimension_status", "description": "更新维度状态（ONLINE/OFFLINE 或 1/2）",
     "inputSchema": obj_schema({"databaseId": DB_PROP,
                                "dimensionIds": {"type": "array", "items": {"type": "integer"}},
                                "status": {"type": ["integer", "string"]}},
                               ["databaseId", "dimensionIds", "status"])},
    {"name": "create_model_relation",
     "description": "创建模型关系：payload 包含 fromModelId/toModelId/joinType/joinConditions/domainId；也支持 fromModelName/toModelName",
     "inputSchema": obj_schema({"databaseId": DB_PROP, "payload": PAYLOAD_PROP},
                               ["databaseId", "payload"])},
    {"name": "update_model_relation",
     "description": "更新模型关系：payload 包含 id 及需要修改的 joinType/joinConditions 等",
     "inputSchema": obj_schema({"databaseId": DB_PROP, "payload": PAYLOAD_PROP},
                               ["databaseId", "payload"])},
    {"name": "delete_model_relation", "description": "删除模型关系",
     "inputSchema": obj_schema({"databaseId": DB_PROP, "relationId": {"type": "integer"}},
                               ["databaseId", "relationId"])},
]


def send(message: dict):
    data = (json.dumps(message, ensure_ascii=False) + "\n").encode("utf-8")
    sys.stdout.buffer.write(data)
    sys.stdout.buffer.flush()


def handle(msg: dict):
    method = msg.get("method")
    msg_id = msg.get("id")
    params = msg.get("params") or {}
    if method == "initialize":
        requested = params.get("protocolVersion") or "2025-06-18"
        return {"jsonrpc": "2.0", "id": msg_id, "result": {
            "protocolVersion": requested,
            "capabilities": {"tools": {"listChanged": False}},
            "serverInfo": {"name": SERVER_NAME, "version": "1.0.0"},
            "instructions": INSTRUCTIONS,
        }}
    if method in ("notifications/initialized", "initialized", "notifications/cancelled"):
        return None
    if method == "ping":
        return {"jsonrpc": "2.0", "id": msg_id, "result": {}}
    if method == "tools/list":
        return {"jsonrpc": "2.0", "id": msg_id, "result": {"tools": TOOLS}}
    if method == "tools/call":
        name = params.get("name")
        arguments = params.get("arguments") or {}
        try:
            value = call_tool(name, arguments)
            return {"jsonrpc": "2.0", "id": msg_id, "result": text_result(value)}
        except Exception as e:
            log(f"[{name}] error: {e}")
            return {"jsonrpc": "2.0", "id": msg_id,
                    "result": text_result(str(e), is_error=True)}
    if msg_id is None:
        return None
    return {"jsonrpc": "2.0", "id": msg_id,
            "error": {"code": -32601, "message": f"Method not found: {method}"}}


def main():
    log(f"[{SERVER_NAME}] starting, base={BASE_URL}")
    for raw_line in sys.stdin.buffer:
        line = raw_line.decode("utf-8", errors="replace").strip()
        if not line:
            continue
        try:
            msg = json.loads(line)
        except Exception as e:
            log(f"invalid json line: {e}")
            continue
        if isinstance(msg, dict):
            try:
                response = handle(msg)
                if response is not None:
                    send(response)
            except Exception as e:
                log(f"unhandled error: {e}")
                if msg.get("id") is not None:
                    send({"jsonrpc": "2.0", "id": msg.get("id"),
                          "error": {"code": -32603, "message": str(e)}})


if __name__ == "__main__":
    main()
