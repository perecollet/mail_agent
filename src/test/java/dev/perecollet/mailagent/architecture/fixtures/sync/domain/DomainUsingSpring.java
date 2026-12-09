package dev.perecollet.mailagent.architecture.fixtures.sync.domain;

import org.springframework.util.Assert;

/** Violates: domain depends on Spring. */
public final class DomainUsingSpring {
    public void check(String value) {
        Assert.hasText(value, "value");
    }
}
