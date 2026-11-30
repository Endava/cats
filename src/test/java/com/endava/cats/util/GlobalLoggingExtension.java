package com.endava.cats.util;

import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLevel;
import io.quarkus.test.junit.callback.QuarkusTestBeforeEachCallback;
import io.quarkus.test.junit.callback.QuarkusTestMethodContext;

public class GlobalLoggingExtension implements QuarkusTestBeforeEachCallback {

    @Override
    public void beforeEach(QuarkusTestMethodContext context) {
        CatsUtil.setCatsLogLevel("ALL");
        PrettyLogger.enableLevels(PrettyLevel.STAR, PrettyLevel.NONE, PrettyLevel.INFO, PrettyLevel.TIMER, PrettyLevel.FATAL);
    }
}
