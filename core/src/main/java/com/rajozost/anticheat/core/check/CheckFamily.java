package com.rajozost.anticheat.core.check;

import java.util.function.Consumer;
import java.util.function.Supplier;

/** What every family of checks has: its settings, where its violations go, and one {@link SubCheck} per rule. */
public abstract class CheckFamily implements RuleSource {

    protected final Supplier<CheckConfig> config;
    protected final ViolationSink sink;
    /** One per rule, in the order the family gave them; a rule judged in several ways has one for each. */
    protected final SubCheck[] checks;

    protected CheckFamily(Supplier<CheckConfig> config, ViolationSink sink, CheckType... types) {
        this.config = config;
        this.sink = sink;
        this.checks = SubCheck.of(config, sink, types);
    }

    protected final CheckSettings settings(CheckType type) {
        return config.get().get(type);
    }

    protected final SubCheck sub(CheckType type) {
        for (SubCheck check : checks) {
            if (check.type == type) {
                return check;
            }
        }
        throw new IllegalArgumentException(type.id() + " is not judged by " + getClass().getSimpleName());
    }

    public final long failures(CheckType type) {
        sub(type); // throws for a rule of another family
        long failures = 0L;
        for (SubCheck check : checks) {
            failures += check.type == type ? check.failures() : 0L;
        }
        return failures;
    }

    public final int violations(CheckType type) {
        sub(type); // throws for a rule of another family
        int violations = 0;
        for (SubCheck check : checks) {
            violations += check.type == type ? check.violations() : 0;
        }
        return violations;
    }

    public final double buffer(CheckType type) {
        return sub(type).buffer();
    }

    /** Of the family's first rule, for the many families that have only one. */
    public final long failures() {
        return checks[0].failures();
    }

    public final int violations() {
        return checks[0].violations();
    }

    @Override
    public final void rules(Consumer<SubCheck> each) {
        for (SubCheck check : checks) {
            each.accept(check);
        }
    }
}
