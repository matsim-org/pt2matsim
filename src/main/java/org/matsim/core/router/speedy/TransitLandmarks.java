package org.matsim.core.router.speedy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.matsim.core.router.util.TravelDisutility;

/**
 * Directed ALT tables for the mapper's expanded graph. MATSim 2027.0-2026w25
 * consolidates the costs of colored approaches into the original node. A
 * minimum from one approach and a minimum to another are not distances to
 * and from the same state. Retain exact rows as in Eqasim's SpeedyALTData.
 */
final class TransitLandmarks {
    final int count;
    private final double[] fromLandmark, toLandmark;

    TransitLandmarks(SpeedyGraph graph, TravelDisutility cost) {
        count = Math.min(16, graph.nodeCount);
        fromLandmark = new double[Math.multiplyExact(count, graph.nodeCount)];
        toLandmark = new double[fromLandmark.length];
        if (count == 0) return;

        // Each worker retains one scratch tree. Completed futures never hold
        // network-sized arrays, and each task writes a distinct table column.
        int[] landmarks = new int[count];
        var selection = new Scratch(graph.nodeCount);
        var scratch = ThreadLocal.withInitial(() -> new Scratch(graph.nodeCount));
        var tasks = new ArrayList<Future<?>>();
        try (var pool = Executors.newFixedThreadPool(4)) {
            for (int i = 0; i < count; i++) {
                final int column = i;
                // Start at the first dense node, then use farthest-first hop distance.
                int source = i == 0 ? 0 : selection.search(graph, landmarks, i, null, false);
                landmarks[i] = source;
                for (boolean reverse : new boolean[] { false, true }) {
                    tasks.add(pool.submit(() -> {
                        var work = scratch.get();
                        work.search(graph, new int[] { source }, 1, cost, reverse);
                        double[] table = reverse ? toLandmark : fromLandmark;
                        for (int state = 0; state < graph.nodeCount; state++) {
                            table[state * count + column] = work.distance[state];
                        }
                    }));
                }
            }
            for (var task : tasks) task.get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while preparing transit landmarks", ex);
        } catch (ExecutionException ex) {
            throw new IllegalStateException("Cannot prepare transit landmarks", ex.getCause());
        }
    }

    private static final class Scratch {
        final double[] distance;
        final DAryMinHeap queue;

        Scratch(int size) {
            distance = new double[size];
            queue = new DAryMinHeap(size, 6);
        }

        // Unit costs select landmarks. Weighted trees use the same directed
        // edges in reverse for d(state, landmark), including turn histories.
        int search(SpeedyGraph graph, int[] sources, int length, TravelDisutility cost, boolean reverse) {
            Arrays.fill(distance, Double.POSITIVE_INFINITY);
            for (int i = 0; i < length; i++) {
                int source = sources[i];
                if (distance[source] == 0) continue;
                distance[source] = 0;
                queue.insert(source, 0);
            }
            var edges = reverse ? graph.getInLinkIterator() : graph.getOutLinkIterator();
            int state = -1;
            while (!queue.isEmpty()) {
                state = queue.poll();
                edges.reset(state);
                while (edges.next()) {
                    int next = reverse ? edges.getFromNodeIndex() : edges.getToNodeIndex();
                    double step = cost == null ? 1 : cost.getLinkMinimumTravelDisutility(graph.getLink(edges.getLinkIndex()));
                    double value = distance[state] + step;
                    if (value < distance[next]) {
                        if (Double.isInfinite(distance[next])) queue.insert(next, value);
                        else queue.decreaseKey(next, value);
                        distance[next] = value;
                    }
                }
            }
            return state;
        }
    }

    // For each eligible approach t, bound both d(L,t)-d(L,n) and d(n,L)-d(t,L).
    // The query-local extrema must bound the cheapest of all eligible approaches.
    void includeGoal(int state, double[] from, double[] to) {
        int row = state * count;
        for (int i = 0; i < count; i++) {
            from[i] = Math.min(from[i], fromLandmark[row + i]);
            to[i] = Math.max(to[i], toLandmark[row + i]);
        }
    }

    double estimate(int state, double[] from, double[] to) {
        int row = state * count;
        double best = 0;
        for (int i = 0; i < count; i++) {
            // Infinity minus infinity contributes no bound in that direction.
            double backward = toLandmark[row + i] - to[i];
            double forward = from[i] - fromLandmark[row + i];
            if (backward > best) best = backward;
            if (forward > best) best = forward;
        }
        return best;
    }
}
