package com.tencent.supersonic.headless.api.pojo.response;

import com.google.common.collect.Lists;
import com.tencent.supersonic.headless.api.pojo.SemanticParseInfo;
import lombok.Data;

import java.io.Serializable;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

@Data
public class ParseResp implements Serializable {
    private final String queryText;
    private ParseState state = ParseState.PENDING;
    private String errorMsg;
    /** 失败原因类别，仅 state=FAILED 时有值；null 表示非大模型调用层面的失败 */
    private ErrorType errorType;
    private List<SemanticParseInfo> selectedParses = Lists.newArrayList();
    private ParseTimeCostResp parseTimeCost = new ParseTimeCostResp();

    public enum ParseState {
        COMPLETED, PENDING, FAILED
    }

    /**
     * 解析失败的原因类别。 LLM_CALL_FAILED 表示大模型调用本身异常（超时、网络、鉴权等），此时再换提示词重试或再用大模型改写报错都没有意义， 上层据此跳过
     * MapModeEnum.ALL 二轮解析与异常提示改写。
     */
    public enum ErrorType {
        LLM_CALL_FAILED
    }

    public ParseResp(String queryText) {
        this.queryText = queryText;
        parseTimeCost.setParseStartTime(System.currentTimeMillis());
    }

    public List<SemanticParseInfo> getSelectedParses() {
        selectedParses = selectedParses.stream()
                .sorted(Comparator.comparingDouble(SemanticParseInfo::getScore).reversed())
                .collect(Collectors.toList());
        generateParseInfoId(selectedParses);
        return selectedParses;
    }

    private void generateParseInfoId(List<SemanticParseInfo> selectedParses) {
        for (int i = 0; i < selectedParses.size(); i++) {
            SemanticParseInfo parseInfo = selectedParses.get(i);
            parseInfo.setId(i + 1);
        }
    }
}
