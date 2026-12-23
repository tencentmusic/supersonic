package com.tencent.supersonic.chat.server.persistence.dataobject;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.util.Date;

@Data
@TableName("s2_chat_query")
public class ChatQueryDO {
    /** */
    @TableId(type = IdType.AUTO)
    private Long questionId;

    /** */
    private Integer agentId;

    /** */
    private Date createTime;

    /** */
    private String userName;

    /** */
    private Integer queryState;

    /** */
    private Long chatId;

    /** */
    private Integer score;

    /** */
    private String feedback;

    /** */
    private String queryText;

    /** */
    private String queryResult;

    private String similarQueries;

    private String parseTimeCost;

    /** 解析终态（ParseResp.ParseState 名称）：PENDING 已创建未完成 / COMPLETED / FAILED */
    private String parseState;

    /** 解析失败原因，parse_state=FAILED 时写入（issue #53：LLM 超时等失败落真实原因） */
    private String parseErrorMsg;
}
