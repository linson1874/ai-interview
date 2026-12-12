package com.itlzy.aiinterview.common;

import lombok.Getter;

/** 业务异常：由 Service 抛出，由全局异常处理器统一转换为标准响应。
 *  @author 林子阳 */
@Getter
public class BusinessException extends RuntimeException {

    private final ResultCode resultCode;
    /** 合同12：稳定业务错误码（如 PDF_TOO_LARGE）；可空 */
    private final String errorCode;

    public BusinessException(ResultCode resultCode, String msg) {
        this(resultCode, msg, null);
    }

    public BusinessException(ResultCode resultCode, String msg, String errorCode) {
        super(msg);
        this.resultCode = resultCode;
        this.errorCode = errorCode;
    }
}
