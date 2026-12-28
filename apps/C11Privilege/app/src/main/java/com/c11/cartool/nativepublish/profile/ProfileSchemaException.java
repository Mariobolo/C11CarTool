package com.c11.cartool.nativepublish.profile;

/** Profile schema/仓库加载失败的类型化异常；code/field 为安全机器码/字段路径，不回显原始配置值。 */
public final class ProfileSchemaException extends Exception {
    public enum Code {
        INVALID_JSON,
        INVALID_ROOT,
        UNKNOWN_SCHEMA_VERSION,
        MISSING_FIELD,
        UNKNOWN_FIELD,
        INVALID_TYPE,
        INVALID_VALUE,
        DUPLICATE_ID,
        CONFLICTING_SCOPE
    }

    public final Code code;
    public final String field;

    public ProfileSchemaException(Code code, String field, String message) {
        super(code + (field == null || field.isEmpty() ? "" : " [" + field + "]") + ": "
                + (message == null ? "" : message));
        if (code == null) throw new IllegalArgumentException("code 不能为空");
        this.code = code;
        this.field = field == null ? "" : field;
    }

    @Override public String toString() {
        return "ProfileSchemaException{code=" + code + ", field='" + field + "', message='"
                + getMessage() + "'}";
    }
}
