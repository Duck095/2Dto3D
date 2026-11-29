package com.exe.morphia3d.repository;

import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.TransactionSystemException;

/** Test-only fault injection: the selected commit succeeds at the database, then its acknowledgement is lost. */
final class TEST_ONLY_CommitAcknowledgementFailureTransactionManager implements PlatformTransactionManager {
    private final PlatformTransactionManager delegate;
    private final int failAfterCommitNumber;
    private final AtomicInteger commits = new AtomicInteger();

    TEST_ONLY_CommitAcknowledgementFailureTransactionManager(
            PlatformTransactionManager delegate, int failAfterCommitNumber) {
        this.delegate = delegate;
        this.failAfterCommitNumber = failAfterCommitNumber;
    }

    @Override public TransactionStatus getTransaction(TransactionDefinition definition) {
        return delegate.getTransaction(definition);
    }

    @Override public void commit(TransactionStatus status) {
        delegate.commit(status);
        if (commits.incrementAndGet() == failAfterCommitNumber) {
            throw new TransactionSystemException("TEST_ONLY_COMMIT_ACKNOWLEDGEMENT_LOST");
        }
    }

    @Override public void rollback(TransactionStatus status) {
        delegate.rollback(status);
    }
}
