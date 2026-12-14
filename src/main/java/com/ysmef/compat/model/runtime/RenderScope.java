package com.ysmef.compat.model.runtime;

/** A thread-confined, nestable context owned by the entire render operation. */
public final class RenderScope<T> {
    private record Node<T>(T value, Node<T> previous) {}
    private final ThreadLocal<Node<T>> current = new ThreadLocal<>();

    public T current() {
        Node<T> node = current.get();
        return node == null ? null : node.value();
    }

    Scope open(T value) {
        Node<T> node = new Node<>(value, current.get());
        current.set(node);
        return new Scope(node);
    }

    /** Paired callbacks for host renderers with separate entry/exit hooks. */
    public void push(T value) {
        current.set(new Node<>(value, current.get()));
    }

    public void pop() {
        Node<T> node = current.get();
        if (node == null || node.previous() == null) current.remove();
        else current.set(node.previous());
    }

    public void clear() { current.remove(); }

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
            pop();
        }
    }
}
