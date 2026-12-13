package com.ysmef.compat.model.runtime;

/** A thread-confined, nestable context owned by the entire render operation. */
final class RenderScope<T> {
    private record Node<T>(T value, Node<T> previous) {}
    private final ThreadLocal<Node<T>> current = new ThreadLocal<>();

    T current() {
        Node<T> node = current.get();
        return node == null ? null : node.value();
    }

    Scope open(T value) {
        Node<T> node = new Node<>(value, current.get());
        current.set(node);
        return new Scope(node);
    }

    void clear() { current.remove(); }

    final class Scope implements AutoCloseable {
        private final Node<T> node;
        private boolean closed;
        private Scope(Node<T> node) { this.node = node; }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            // A disconnect/clear revokes every older scope; unwinding cannot restore its world.
            if (current.get() != node) return;
            if (node.previous() == null) current.remove();
            else current.set(node.previous());
        }
    }
}
