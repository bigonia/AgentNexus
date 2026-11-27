package com.zwbd.agentnexus.sdui.preview;

/** Stable error code with a concise, actionable reason. */
public class LuaPreviewException extends IllegalStateException {
    public final String code;
    public LuaPreviewException(String message) { super(message); code = message.split(":", 2)[0]; }
    public LuaPreviewException(String message, Throwable cause) { super(message, cause); code = message.split(":", 2)[0]; }
}
