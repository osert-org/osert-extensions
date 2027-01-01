package org.osert.extensions.authorisation;

import osertsuite.core.SuiteContext;
import osertsuite.core.ToolModule;

import java.nio.file.Path;

/**
 * Tests access control across several accounts at once. Each account is logged in in a browser of its own; while
 * armed, every request of the master account that is in scope is repeated with the live session of each account, and
 * the responses are compared in a matrix.
 */
public final class AuthorisationAnalyser implements ToolModule {

    private Engine engine;
    private Panel panel;
    private SuiteContext ctx;

    @Override public String name() {
        return "authorisation";
    }

    /** Its tab stands with the suite's own tools, after Locator. */
    @Override public String placeAfter() {
        return "locator";
    }

    @Override public void init(SuiteContext ctx) {
        this.ctx = ctx;
        Path root = Path.of(System.getProperty("user.home"), ".osertsuite", "authorisation-analyser", "profiles");
        this.engine = new Engine(ctx, root);
    }

    @Override public Tab[] tabs() {
        panel = new Panel(ctx, engine);
        return new Tab[] { new Tab("Authorisation", panel.component()) };
    }

    @Override public void shutdown() {
        if (panel != null) panel.close();
        if (engine != null) engine.shutdown();
    }

    @Override public java.io.Serializable saveState() {
        return panel == null ? null : panel.state();
    }

    @Override public void restoreState(java.io.Serializable state) {
        if (panel != null && state instanceof java.util.Map<?, ?> map) panel.restore(map);
    }
}
