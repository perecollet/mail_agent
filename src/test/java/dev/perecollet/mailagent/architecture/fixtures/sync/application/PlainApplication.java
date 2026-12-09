package dev.perecollet.mailagent.architecture.fixtures.sync.application;

import dev.perecollet.mailagent.architecture.fixtures.sync.domain.PlainDomain;

/** Compliant: application depends only on the domain. */
public class PlainApplication {
    PlainDomain create() {
        return new PlainDomain("example");
    }
}
