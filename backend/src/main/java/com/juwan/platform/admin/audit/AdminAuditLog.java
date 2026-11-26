package com.juwan.platform.admin.audit;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.juwan.platform.admin.AdminFields;
import com.juwan.platform.admin.audit.AdminAuditLogMapper.Action;
import com.juwan.platform.admin.audit.AdminAuditLogMapper.Append;
import com.juwan.platform.admin.audit.AdminAuditLogMapper.Entry;
import com.juwan.platform.common.api.PageResult;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/** 在治理操作的事务或房间流程中追加审计记录。 */
@Service
@RequiredArgsConstructor
public class AdminAuditLog {

    private final AdminAuditLogMapper mapper;
    private final ObjectMapper json;

    public void append(
            long adminId,
            Action action,
            String type,
            Object targetId,
            String reason,
            Object detail
    ) {
        mapper.append(new Append(
                adminId,
                action,
                type,
                targetId.toString(),
                reason,
                detail == null ? null : json.valueToTree(detail).toString()
        ));
    }

    public PageResult<Entry> list(int page, int size) {
        Page<Entry> pagination = AdminFields.page(page, size);
        List<Entry> entries = mapper.list(pagination);
        return new PageResult<>(
                page,
                size,
                pagination.getTotal(),
                entries
        );
    }
}
