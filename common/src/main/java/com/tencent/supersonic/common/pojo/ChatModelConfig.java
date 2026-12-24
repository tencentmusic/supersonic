package com.tencent.supersonic.common.pojo;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.tencent.supersonic.common.util.AESEncryptionUtil;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 大模型连接配置。apiKey 输出侧始终缺位：REST 模型列表与 MCP 任何响应都不回显秘钥（owner #59 决议）， 前端编辑表单因此拿不到原值——updateChatModel
 * 对空/缺位 apiKey 保留库内原值，仅非空才覆盖。
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class ChatModelConfig implements Serializable {
    private static final long serialVersionUID = 1L;
    private String provider;
    private String baseUrl;
    /** 输出侧始终缺位（REST/MCP 不回显）；输入侧空/缺位表示沿用库内原值 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String apiKey;
    /** 仅 testConnection 请求携带：apiKey 为空时按该 id 回填库内原值；WRITE_ONLY 保证不随任何响应/持久化输出 */
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    private Integer id;
    private String modelName;
    private String apiVersion;
    private Double temperature = 0.0d;
    /** 单次大模型请求的超时时间（秒），即「模型管理 → 编辑大模型」里的“超时时间(秒)”，默认 60 */
    private Long timeOut = 60L;
    private String endpoint;
    private String secretKey;
    private Double topP;
    /**
     * HTTP 层重试次数（langchain4j 客户端，含超时/5xx 等任何异常的重试），默认 3，无 UI 字段，随 config 存于 s2_chat_model.config
     */
    private Integer maxRetries = 3;
    private Boolean logRequests = false;
    private Boolean logResponses = false;
    private Boolean enableSearch = false;
    private Boolean jsonFormat = false;
    private String jsonFormatType = "json_schema";

    public String keyDecrypt() {
        return AESEncryptionUtil.aesDecryptECB(getApiKey());
    }
}
