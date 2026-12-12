package com.itlzy.aiinterview.common;

import lombok.Data;

/** 统一响应体：code + msg + data + 可选 errorCode。
 *  @author 林子阳 */
@Data
public class Result<T> {
    private Integer code;
    private String msg;
    private T data;
    /** 合同12：稳定业务错误码（如 PDF_TOO_LARGE），与数字 code 并存；可空 */
    private String errorCode;

    private Result(Integer code, String msg, T data) {
        this.code = code;
        this.msg = msg;
        this.data = data;
    }

    private Result(Integer code, String msg, T data, String errorCode) {
        this.code = code;
        this.msg = msg;
        this.data = data;
        this.errorCode = errorCode;
    }

    /** 通用装盘入口：码值统一来自 ResultCode 枚举（收口魔法数字） */
    public static <T> Result<T> of(ResultCode resultCode, String msg) {
        return new Result<>(resultCode.getCode(), msg, null);
    }

    public static <T> Result<T> of(ResultCode resultCode, String msg, String errorCode) {
        return new Result<>(resultCode.getCode(), msg, null, errorCode);
    }

    /** 成功响应：code=0 */
    public static <T> Result<T> ok(String msg) {
        return of(ResultCode.SUCCESS, msg);
    }

    /** 成功且携带数据 */
    public static <T> Result<T> okData(T data) {
        return new Result<>(ResultCode.SUCCESS.getCode(), "ok", data);
    }

    /** 错误响应 */
    public static <T> Result<T> err(ResultCode resultCode, String msg) {
        return new Result<>(resultCode.getCode(), msg, null);
    }

    public static <T> Result<T> err(ResultCode resultCode, String msg, String errorCode) {
        return new Result<>(resultCode.getCode(), msg, null, errorCode);
    }
}
