package com.pockide.environment;

interface PcStep {
    String name();
    void run(PcCtx c) throws PcException;
}
