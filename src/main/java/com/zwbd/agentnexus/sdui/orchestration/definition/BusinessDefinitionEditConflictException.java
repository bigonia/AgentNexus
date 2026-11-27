package com.zwbd.agentnexus.sdui.orchestration.definition;

/** Raised when the current definition changed after an editor loaded it. */
public class BusinessDefinitionEditConflictException extends RuntimeException {

    public BusinessDefinitionEditConflictException(String businessId) {
        super("业务 " + businessId + " 已被其他操作修改。请刷新并合并本地修改后再保存。");
    }
}
