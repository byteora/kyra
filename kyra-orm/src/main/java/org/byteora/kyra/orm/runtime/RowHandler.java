package org.byteora.kyra.orm.runtime;

/**
 * Receives one mapped row while the JDBC resources are open. Throwing an exception
 * stops iteration, including checked exceptions from a downstream writer.
 */
@FunctionalInterface
public interface RowHandler<T, E extends Exception> {
    void accept(T row) throws E;
}
