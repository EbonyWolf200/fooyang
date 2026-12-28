package org.fooyin.mobile;

import java.util.ArrayList;
import java.util.List;

/** One-shot queue positions chosen explicitly, separate from random/shuffle selection. */
final class PlayNextOrder {
  private final ArrayList<Integer> pending = new ArrayList<>();

  void inserted(int index, boolean playNext) {
    for (int i = 0; i < pending.size(); i++)
      if (pending.get(i) >= index) pending.set(i, pending.get(i) + 1);
    if (playNext) pending.add(0, index);
  }

  void removed(int index) { FooyinLogic.removeFromOrder(pending, index); }

  void started(int index) { pending.remove(Integer.valueOf(index)); }

  void clear() { pending.clear(); }

  int peek(boolean manual, int repeat) {
    return pending.isEmpty() || (!manual && repeat == 2) ? -1 : pending.get(0);
  }

  boolean contains(int index) { return pending.contains(index); }

  List<Integer> displayOrder(List<Integer> order, int current) {
    if (pending.isEmpty()) return order;
    ArrayList<Integer> result = new ArrayList<>(order);
    result.removeAll(pending);
    result.addAll(result.indexOf(current) + 1, pending);
    return result;
  }

  String save() { return FooyinLogic.encodeOrder(pending); }

  void restore(String value, int size, int current) {
    clear();
    for (String part : value.split(",")) {
      try {
        int i = Integer.parseInt(part);
        if (i >= 0 && i < size && i != current && !pending.contains(i)) pending.add(i);
      } catch (NumberFormatException ignored) {}
    }
  }
}
