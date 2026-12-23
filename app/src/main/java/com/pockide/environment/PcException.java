package com.pockide.environment;

class PcException extends Exception {
    public PcException(String message) { super(message); }
    public PcException(String message, Throwable cause) { super(message, cause); }
}
