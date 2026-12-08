package com.zeqi.worker.utils;

/** 平台页面明确阻止继续投递的原因。 */
public enum DeliveryBlock {
    NONE,
    LOGIN_REQUIRED,
    VERIFICATION_REQUIRED,
    LIMIT_REACHED;

    public boolean loginExpired() {
        return this == LOGIN_REQUIRED;
    }

    public boolean riskPaused() {
        return this == VERIFICATION_REQUIRED || this == LIMIT_REACHED;
    }
}
