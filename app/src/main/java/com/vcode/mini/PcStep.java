package com.vcode.mini;

interface PcStep {
    String name();
    void run(PcCtx c) throws PcException;
}
