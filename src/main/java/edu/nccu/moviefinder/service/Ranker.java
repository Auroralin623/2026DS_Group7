package edu.nccu.moviefinder.service;

import edu.nccu.moviefinder.model.WebTree;
import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class Ranker {

    /** 依網站總分由高到低排序。 */
    public void sort(List<WebTree> trees) {
        sort(trees, Comparator.comparingDouble(WebTree::getTotalScore).reversed());
    }

    /**
     * 依 order 由前到後排序(order 認為較小的排在前面)。
     * AI 重新排序也用這個方法,所以所有排序都是自己實作的 QuickSort。
     */
    public <T> void sort(List<T> items, Comparator<? super T> order) {
        if (items == null || items.size() <= 1) {
            return;
        }

        quickSort(items, order, 0, items.size() - 1);
    }

    private <T> void quickSort(List<T> items, Comparator<? super T> order, int low, int high) {
        if (low >= high) {
            return;
        }

        int pivotIndex = partition(items, order, low, high);

        quickSort(items, order, low, pivotIndex - 1);
        quickSort(items, order, pivotIndex + 1, high);
    }

    private <T> int partition(List<T> items, Comparator<? super T> order, int low, int high) {
        T pivot = items.get(high);
        int i = low - 1;

        for (int j = low; j < high; j++) {
            if (order.compare(items.get(j), pivot) < 0) {
                i++;
                swap(items, i, j);
            }
        }

        swap(items, i + 1, high);
        return i + 1;
    }

    private <T> void swap(List<T> items, int i, int j) {
        T temp = items.get(i);
        items.set(i, items.get(j));
        items.set(j, temp);
    }
}
