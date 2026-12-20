package com.tencent.supersonic.chat.server.agent;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(callSuper = true)
public class DatasourceTool extends AgentTool {

    private List<Long> databaseIds = new ArrayList<>();
    private Boolean allowMaintain = true;
    private List<String> exampleQuestions;
}
