package com.schedule.assistant.data;

import android.app.Application;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
import androidx.room.Room;

import com.schedule.assistant.data.dao.ShiftTypeDao;
import com.schedule.assistant.data.entity.ShiftTypeEntity;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, application = Application.class)
public class SortOrderDaoTest {
    @Rule public InstantTaskExecutorRule executorRule = new InstantTaskExecutorRule();

    private AppDatabase database;
    private ShiftTypeDao dao;
    private long first;
    private long second;
    private long third;

    @Before public void openDatabase() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase.class)
                .allowMainThreadQueries().build();
        dao = database.shiftTypeDao();
        first = insert("First", 100, true);
        second = insert("Second", 200, true);
        third = insert("Third", 300, false);
    }

    @After public void closeDatabase() {
        database.close();
    }

    @Test public void newTypesAppendRatherThanSortingByUpdateTime() {
        assertEquals(List.of(first, second, third), ids(dao.getAllTypesSync()));
        assertEquals(List.of(0L, 1L, 2L), orders());
    }

    @Test public void newTypeAppendsEvenWhenCallerSuppliesAnOldOrder() {
        ShiftTypeEntity added = new ShiftTypeEntity("Added", "-", "-", 1);
        added.setSortOrder(0);
        long id = dao.insert(added);
        assertEquals(List.of(first, second, third, id), ids(dao.getAllTypesSync()));
        assertEquals(List.of(0L, 1L, 2L, 3L), orders());
    }

    @Test public void emptyOrderIsValidOnlyForAnEmptyTable() {
        assertRejected(List.of());
        database.clearAllTables();
        dao.saveOrder(List.of());
        assertTrue(dao.getAllTypesSync().isEmpty());
    }

    @Test public void reorderChangesOnlyOrderAndAllQueriesAgree() throws Exception {
        ShiftTypeEntity original = dao.getShiftTypeByIdDirect(first);
        saveOrder(List.of(third, second, first));

        ShiftTypeEntity moved = dao.getShiftTypeByIdDirect(first);
        assertEquals(original.getId(), moved.getId());
        assertEquals(original.getName(), moved.getName());
        assertEquals(original.getStartTime(), moved.getStartTime());
        assertEquals(original.getEndTime(), moved.getEndTime());
        assertEquals(original.getColor(), moved.getColor());
        assertEquals(original.isDefault(), moved.isDefault());
        assertEquals(original.getType(), moved.getType());
        assertEquals(original.getUpdateTime(), moved.getUpdateTime());
        assertEquals(List.of(third, second, first), ids(dao.getAllTypesSync()));
        assertEquals(List.of(third, second, first), ids(observed(dao.getAllShiftTypes())));
        assertEquals(List.of(second, first), ids(observed(dao.getDefaultShiftTypes())));
        assertEquals(List.of(0L, 1L, 2L), orders());
    }

    @Test public void staleEditorCannotOverwriteSavedOrder() {
        ShiftTypeEntity stale = dao.getShiftTypeByIdDirect(first);
        saveOrder(List.of(third, second, first));
        stale.setName("Edited");
        stale.setStartTime("09:00");
        stale.setColor(42);
        stale.setUpdateTime(900);
        dao.update(stale);

        assertEquals(List.of(third, second, first), ids(dao.getAllTypesSync()));
        ShiftTypeEntity edited = dao.getShiftTypeByIdDirect(first);
        assertEquals("Edited", edited.getName());
        assertEquals("09:00", edited.getStartTime());
        assertEquals(42, edited.getColor());
        assertEquals(900, edited.getUpdateTime());
        assertEquals(List.of(0L, 1L, 2L), orders());
    }

    @Test public void sortingCannotOverwriteLatestContentEdit() {
        ShiftTypeEntity edit = dao.getShiftTypeByIdDirect(second);
        edit.setName("Latest");
        edit.setUpdateTime(1000);
        dao.update(edit);
        saveOrder(List.of(third, second, first));

        assertEquals("Latest", dao.getShiftTypeByIdDirect(second).getName());
        assertEquals(1000, dao.getShiftTypeByIdDirect(second).getUpdateTime());
    }

    @Test public void createAfterReorderAppendsAndDeletePreservesRelativeOrder() {
        saveOrder(List.of(third, second, first));
        dao.delete(dao.getShiftTypeByIdDirect(second));
        long added = insert("Added", 9999, false);
        assertEquals(List.of(third, first, added), ids(dao.getAllTypesSync()));
        assertEquals(List.of(0L, 2L, 3L), orders());
    }

    @Test public void missingIdRejectsWholeOrder() {
        assertRejected(List.of(third, first));
    }

    @Test public void duplicateIdRejectsWholeOrder() {
        assertRejected(List.of(third, third, first));
    }

    @Test public void invalidIdRejectsWholeOrder() {
        assertRejected(List.of(third, second, Long.MAX_VALUE));
    }

    @Test public void deletedTypeRejectsStaleFullList() {
        dao.delete(dao.getShiftTypeByIdDirect(second));
        assertRejected(List.of(third, second, first));
    }

    @Test public void newlyAddedTypeRejectsStaleFullList() {
        insert("Added", 400, false);
        assertRejected(List.of(third, second, first));
    }

    @Test public void nullIdsRejectWithoutAnyWrite() {
        assertRejected(Arrays.asList(third, null, first));
        assertRejected(null);
    }

    @Test public void writeFailureRollsBackEarlierOrderUpdates() {
        List<ShiftTypeEntity> before = dao.getAllTypesSync();
        List<Long> beforeOrders = orders();
        database.getOpenHelper().getWritableDatabase().execSQL(
                "CREATE TRIGGER fail_order BEFORE UPDATE OF sortOrder ON shift_types "
                        + "WHEN NEW.id = " + second
                        + " BEGIN SELECT RAISE(ABORT, 'injected order failure'); END");
        assertThrows(RuntimeException.class, () -> saveOrder(List.of(third, second, first)));
        assertEquals(ids(before), ids(dao.getAllTypesSync()));
        assertEquals(beforeOrders, orders());
    }

    @Test public void equalOrderFallsBackToIdNotUpdateTime() {
        database.getOpenHelper().getWritableDatabase()
                .execSQL("UPDATE shift_types SET sortOrder = 0");
        assertEquals(List.of(first, second, third), ids(dao.getAllTypesSync()));
    }

    @Test public void defaultsHaveDeterministicOrderAndAreNeverReseeded() {
        database.clearAllTables();
        dao.seedDefaultTypesIfEmpty();
        List<ShiftTypeEntity> seeded = dao.getAllTypesSync();
        assertEquals(3, seeded.size());
        assertTrue(seeded.stream().allMatch(ShiftTypeEntity::isDefault));
        assertEquals(List.of(0L, 1L, 2L), orders());
        List<Long> reversed = ids(seeded);
        Collections.reverse(reversed);
        saveOrder(reversed);
        dao.seedDefaultTypesIfEmpty();
        assertEquals(reversed, ids(dao.getAllTypesSync()));
    }

    private void assertRejected(List<Long> submitted) {
        List<Long> before = ids(dao.getAllTypesSync());
        assertThrows(IllegalArgumentException.class, () -> saveOrder(submitted));
        assertEquals(before, ids(dao.getAllTypesSync()));
    }

    private long insert(String name, long updated, boolean builtIn) {
        ShiftTypeEntity type = new ShiftTypeEntity(name, "08:00", "18:00", 7);
        type.setUpdateTime(updated);
        type.setDefault(builtIn);
        return dao.insert(type);
    }

    private List<Long> orders() {
        List<Long> result = new ArrayList<>();
        try (android.database.Cursor cursor = database.getOpenHelper().getReadableDatabase()
                .query("SELECT sortOrder FROM shift_types ORDER BY sortOrder ASC, id ASC")) {
            while (cursor.moveToNext()) result.add(cursor.getLong(0));
        }
        return result;
    }

    private void saveOrder(List<Long> ids) {
        dao.saveOrder(ids);
    }

    private static List<Long> ids(List<ShiftTypeEntity> types) {
        List<Long> result = new ArrayList<>();
        for (ShiftTypeEntity type : types) result.add(type.getId());
        return result;
    }

    private static List<ShiftTypeEntity> observed(LiveData<List<ShiftTypeEntity>> source)
            throws InterruptedException {
        java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(1);
        Observer<List<ShiftTypeEntity>> observer = value -> ready.countDown();
        source.observeForever(observer);
        try {
            assertTrue(ready.await(5, java.util.concurrent.TimeUnit.SECONDS));
            return source.getValue();
        } finally {
            source.removeObserver(observer);
        }
    }
}
