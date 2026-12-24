package com.civilization;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

final class Pathfinder {
    private static final double BODY = 1.8;
    private static final int CLIMB = 10;
    private static final int DESCEND = 16;
    private static final int[][] SIDES = new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    static Pathfinder.Goal near(final int n, final int count, final int index, final int total) {
        return new Pathfinder.Goal() {
            @Override
            public boolean reached(Pathfinder.Node node) {
                return Math.abs(node.x - n) + Math.abs(node.z - index) <= total && Math.abs(node.y - count) <= 1;
            }

            @Override
            public double estimate(Pathfinder.Node node) {
                return Math.abs(node.x - n) + Math.abs(node.z - index) + Math.abs(node.y - count);
            }
        };
    }

    private static boolean open(Pathfinder.Terrain terrain, int n, int count, int index) {
        return terrain.door(n, count, index) || !terrain.danger(n, count, index) && terrain.height(n, count, index) == 0.0;
    }

    static double floor(Pathfinder.Terrain terrain, int n, int count, int index) {
        if (terrain.rough() && terrain.water(n, count, index)) {
            // nada por cima, não anda pelo fundo
            return Double.NaN;
        }

        if (!terrain.danger(n, count, index) && !terrain.danger(n, count - 1, index)) {
            double amount = terrain.door(n, count, index) ? 0.0 : terrain.height(n, count, index);
            if (amount > 0.5) {
                return Double.NaN;
            } else {
                double d;
                if (amount > 0.0) {
                    d = count + amount;
                } else {
                    if (terrain.door(n, count - 1, index)) {
                        return Double.NaN;
                    }

                    double height = terrain.height(n, count - 1, index);
                    if (terrain.rough()) {
                        // jeito difícil: também boia na água e pisa em cama, cerca, neve...
                        if (height == 0.0 && terrain.water(n, count - 1, index) && !terrain.water(n, count, index)) {
                            height = 0.8;
                        }

                        if (height <= 0.0 || height > 1.5) {
                            return Double.NaN;
                        }
                    } else if (height < 0.75 || height > 1.0) {
                        return Double.NaN;
                    }

                    d = count - 1 + height;
                }

                for (int i = count + 1; i < d + 1.8; i++) {
                    if (!open(terrain, n, i, index)) {
                        return Double.NaN;
                    }
                }

                return d;
            }
        } else {
            return Double.NaN;
        }
    }

    static boolean standable(Pathfinder.Terrain terrain, int n, int count, int index) {
        return !Double.isNaN(floor(terrain, n, count, index));
    }

    static Pathfinder.Node settle(Pathfinder.Terrain terrain, int n, int count, int index) {
        for (int total : new int[]{0, -1, 1, -2, 2}) {
            if (standable(terrain, n, count + total, index)) {
                return new Pathfinder.Node(n, count + total, index);
            }
        }

        return null;
    }

    private static boolean column(Pathfinder.Terrain terrain, int n, int count, double amount, double d) {
        for (int i = (int)Math.floor(amount); i <= (int)Math.floor(d - 1.0E-6); i++) {
            if (!open(terrain, n, i, count)) {
                return false;
            }
        }

        return true;
    }

    private static void neighbours(Pathfinder.Terrain terrain, Pathfinder.Node node, double feet, List<Pathfinder.Node> nodes) {
        nodes.clear();

        for (int[] numbers : SIDES) {
            int n = node.x + numbers[0];
            int count = node.z + numbers[1];

            if (terrain.rough()) {
                climbs(terrain, node, feet, n, count, nodes);
            }

            for (int i = 1; i >= -3; i--) {
                double amount = floor(terrain, n, node.y + i, count);
                if (!Double.isNaN(amount)) {
                    double d = amount - feet;
                    if (!(d > 1.2) && !(d < -3.2)) {
                        boolean ok = d <= 1.0 && terrain.stair(n, node.y + i, count);
                        if ((!(d > 0.6) || column(terrain, node.x, node.z, feet + 1.8, (ok ? feet + 0.5 : amount) + 1.8))
                            && (!(d < -0.6) || column(terrain, n, count, amount + 1.8, feet + 1.8))) {
                            nodes.add(new Pathfinder.Node(n, node.y + i, count));
                        }
                    }
                }
            }
        }
    }

    // jeito difícil: escala paredes de até CLIMB blocos e desce de até DESCEND, só pelo ar livre
    private static void climbs(Pathfinder.Terrain terrain, Pathfinder.Node from, double feet, int x, int z, List<Pathfinder.Node> out) {
        for (int up = 1; up <= CLIMB; up++) {
            double top = floor(terrain, x, from.y + up, z);
            if (!Double.isNaN(top) && top - feet > 1.2) {
                if (column(terrain, from.x, from.z, feet + BODY, top + BODY)) {
                    out.add(new Pathfinder.Node(x, from.y + up, z));
                }
                break;
            }
        }

        for (int down = 3; down <= DESCEND; down++) {
            double low = floor(terrain, x, from.y - down, z);
            if (!Double.isNaN(low) && low - feet < -3.2) {
                if (column(terrain, x, z, low + BODY, feet + BODY)) {
                    out.add(new Pathfinder.Node(x, from.y - down, z));
                }
                break;
            }
        }
    }

    static Pathfinder.Result find(Pathfinder.Terrain terrain, Pathfinder.Node node, Pathfinder.Goal goal, int n) {
        PriorityQueue<Pathfinder.Open> opens = new PriorityQueue<>((Pathfinder.Open open, Pathfinder.Open o) -> Double.compare(open.score, o.score));
        HashMap<Pathfinder.Node, Double> amountByKey = new HashMap<>();
        HashMap<Pathfinder.Node, Pathfinder.Node> nodeByKey = new HashMap<>();
        HashSet<Pathfinder.Node> nodes = new HashSet<>();
        ArrayList<Pathfinder.Node> otherNodes = new ArrayList<>(8);
        amountByKey.put(node, 0.0);
        opens.add(new Pathfinder.Open(node, goal.estimate(node)));
        Pathfinder.Node next = node;

        while (!opens.isEmpty() && nodes.size() < n) {
            Pathfinder.Node step = ((Pathfinder.Open)opens.poll()).node;
            if (nodes.add(step)) {
                if (goal.reached(step)) {
                    return new Pathfinder.Result(trace(nodeByKey, step), true, false);
                }

                if (goal.estimate(step) < goal.estimate(next)) {
                    next = step;
                }

                double amount = floor(terrain, step.x, step.y, step.z);
                if (Double.isNaN(amount)) {
                    amount = step.y;
                }

                neighbours(terrain, step, amount, otherNodes);

                for (Pathfinder.Node around : otherNodes) {
                    double d = (Double)amountByKey.get(step) + 1.0 + Math.abs(around.y - step.y) * 0.5
                        + (terrain.rough() ? 2.0 * Math.max(0, Math.abs(around.y - step.y) - 1) + (terrain.water(around.x, around.y - 1, around.z) ? 2.0 : 0.0) : 0.0);
                    if (!nodes.contains(around) && !(d >= amountByKey.getOrDefault(around, Double.MAX_VALUE))) {
                        amountByKey.put(around, d);
                        nodeByKey.put(around, step);
                        opens.add(new Pathfinder.Open(around, d + goal.estimate(around)));
                    }
                }
            }
        }

        return new Pathfinder.Result(trace(nodeByKey, next), false, opens.isEmpty());
    }

    private static List<Pathfinder.Node> trace(Map<Pathfinder.Node, Pathfinder.Node> nodeByKey, Pathfinder.Node node) {
        ArrayList arrayList = new ArrayList();
        Pathfinder.Node next = node;

        while (next != null) {
            arrayList.add(next);
            next = (Pathfinder.Node)nodeByKey.get(next);
        }

        Collections.reverse(arrayList);
        return arrayList;
    }

    static List<Pathfinder.Node> smooth(Pathfinder.Terrain terrain, List<Pathfinder.Node> nodes) {
        ArrayList arrayList = new ArrayList(nodes);

        for (int i = 1; i + 1 < arrayList.size(); i++) {
            Pathfinder.Node node = (Pathfinder.Node)arrayList.get(i - 1);
            Pathfinder.Node next = (Pathfinder.Node)arrayList.get(i);
            Pathfinder.Node step = (Pathfinder.Node)arrayList.get(i + 1);
            if (node.y == next.y && next.y == step.y && Math.abs(step.x - node.x) == 1 && Math.abs(step.z - node.z) == 1) {
                int n = node.x + step.x - next.x;
                int count = node.z + step.z - next.z;
                if (!terrain.door(node.x, node.y, node.z)
                    && !terrain.door(next.x, next.y, next.z)
                    && !terrain.door(step.x, step.y, step.z)
                    && !terrain.door(n, next.y, count)
                    && standable(terrain, n, next.y, count)
                    && terrain.height(node.x, node.y, node.z) == terrain.height(step.x, step.y, step.z)) {
                    arrayList.remove(i);
                }
            }
        }

        return arrayList;
    }

    interface Goal {
        boolean reached(Pathfinder.Node node);

        double estimate(Pathfinder.Node node);
    }

    record Node(int x, int y, int z) {
    }

    private record Open(Pathfinder.Node node, double score) {
    }

    record Result(List<Pathfinder.Node> path, boolean reached, boolean exhausted) {
    }

    interface Terrain {
        double height(int n, int count, int index);

        boolean door(int n, int count, int index);

        boolean danger(int n, int count, int index);

        // procura pelo jeito difícil (escalando e nadando)?
        default boolean rough() {
            return false;
        }

        default boolean water(int x, int y, int z) {
            return false;
        }

        default boolean stair(int n, int count, int index) {
            return false;
        }
    }
}
