package com.tencent.supersonic.headless.server.persistence.dataobject;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.util.Date;

@Data
@TableName("s2_mcp_token")
public class McpTokenDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String name;

    private String token;

    /** model ids in json array */
    private String modelIds;

    /** 1 enabled, 2 disabled */
    private Integer status;

    private Date createdAt;

    private String createdBy;

    private Date updatedAt;

    private String updatedBy;
}
