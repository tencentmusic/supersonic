package com.tencent.supersonic.common.pojo;

import com.tencent.supersonic.common.util.AESEncryptionUtil;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class ChatModelConfig implements Serializable {
    private static final long serialVersionUID = 1L;
    private String provider;
    private String baseUrl;
    private String apiKey;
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
