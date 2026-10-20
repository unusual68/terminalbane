package com.terminalbane.client.obj;

/** 【第32轮修144】OBJ 解析异常。 */
public class ModelFormatException extends RuntimeException {
    public ModelFormatException(String message) {
        super(message);
    }

    public ModelFormatException(String message, Throwable cause) {
        super(message, cause);
    }
}