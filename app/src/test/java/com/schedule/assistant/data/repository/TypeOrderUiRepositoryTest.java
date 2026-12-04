package com.schedule.assistant.data.repository;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import com.schedule.assistant.data.dao.ShiftTypeDao;
import com.schedule.assistant.data.entity.ShiftTypeEntity;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.Executor;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class TypeOrderUiRepositoryTest {
    private final Queue<Runnable> background = new ArrayDeque<>();
    private final List<List<Long>> saved = new ArrayList<>();
    private RuntimeException failure;
    private ShiftTypeDao dao;
    private ShiftTypeRepository repository;
    private final Result result = new Result();

    @Before public void setup() throws Exception {
        dao = mock(ShiftTypeDao.class, invocation -> {
            if ("saveOrder".equals(invocation.getMethod().getName())) {
                if (failure != null) throw failure;
                saved.add(new ArrayList<>(invocation.getArgument(0)));
                return null;
            }
            return RETURNS_DEFAULTS.answer(invocation);
        });
        Constructor<ShiftTypeRepository> constructor;
        try {
            constructor = ShiftTypeRepository.class.getDeclaredConstructor(
                    ShiftTypeDao.class, Executor.class, Executor.class);
        } catch (NoSuchMethodException missing) {
            throw new AssertionError("Repository 尚无可验证的后台写入/主线程结果入口", missing);
        }
        constructor.setAccessible(true);
        Executor main = runnable -> new Handler(Looper.getMainLooper()).post(runnable);
        repository = constructor.newInstance(dao, (Executor) background::add, main);
    }

    @Test public void orderIsCopiedAndWrittenInBackgroundThenSuccessReturnsOnMain() throws Exception {
        List<Long> draft = new ArrayList<>(List.of(3L, 1L, 2L));
        save(draft);
        draft.clear();
        assertTrue(saved.isEmpty());
        assertEquals(0, result.calls);
        runBackground();
        assertEquals(List.of(List.of(3L, 1L, 2L)), saved);
        assertEquals(0, result.calls);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, result.calls);
        assertTrue(result.success);
        assertSame(Looper.getMainLooper().getThread(), result.thread);
    }

    @Test public void actualBackgroundFailureReturnsOnceOnMainWithoutSuccess() throws Exception {
        failure = new IllegalStateException("完整顺序校验失败");
        save(List.of(2L, 1L));
        runBackground();
        assertEquals(0, result.calls);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, result.calls);
        assertFalse(result.success);
        assertTrue(result.error.contains("完整顺序校验失败"));
        assertSame(Looper.getMainLooper().getThread(), result.thread);
        assertTrue(saved.isEmpty());
    }

    @Test public void rejectedBackgroundSubmissionAlsoReportsError() throws Exception {
        Constructor<ShiftTypeRepository> constructor = ShiftTypeRepository.class.getDeclaredConstructor(
                ShiftTypeDao.class, Executor.class, Executor.class);
        constructor.setAccessible(true);
        Executor rejecting = runnable -> {
            throw new java.util.concurrent.RejectedExecutionException("后台不可用");
        };
        Executor main = runnable -> new Handler(Looper.getMainLooper()).post(runnable);
        repository = constructor.newInstance(dao, rejecting, main);
        save(List.of(2L, 1L));
        assertEquals(0, result.calls);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, result.calls);
        assertFalse(result.success);
        assertTrue(result.error.contains("后台不可用"));
        verifyNoInteractions(dao);
    }

    @Test public void insertFailureIsNotSilentlyReportedAsSuccess() throws Exception {
        ShiftTypeEntity type = new ShiftTypeEntity("新增", "08:00", "18:00", 0xff2196f3);
        when(dao.insert(type)).thenThrow(new IllegalStateException("磁盘写入失败"));
        mutate("insert", type);
        runBackground();
        assertEquals(0, result.calls);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, result.calls);
        assertFalse(result.success);
        assertTrue(result.error.contains("磁盘写入失败"));
    }

    @Test public void updateFailureIsDeliveredOnlyAfterActualDatabaseWrite() throws Exception {
        ShiftTypeEntity type = new ShiftTypeEntity("编辑", "08:00", "18:00", 0xff2196f3);
        doThrow(new IllegalStateException("更新失败")).when(dao).update(type);
        mutate("update", type);
        verifyNoInteractions(dao);
        runBackground();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, result.calls);
        assertFalse(result.success);
        assertTrue(result.error.contains("更新失败"));
    }

    private void save(List<Long> ids) throws Exception {
        invoke("saveOrder", List.class, ids);
    }

    private void mutate(String name, ShiftTypeEntity type) throws Exception {
        invoke(name, ShiftTypeEntity.class, type);
    }

    private void invoke(String name, Class<?> argumentType, Object value) throws Exception {
        try {
            Method method = ShiftTypeRepository.class.getMethod(
                    name, argumentType, ShiftRepository.RepositoryCallback.class);
            method.invoke(repository, value, result);
        } catch (NoSuchMethodException missing) {
            throw new AssertionError("缺少真实异步结果行为: " + name, missing);
        }
    }

    private void runBackground() throws InterruptedException {
        Runnable task = background.remove();
        java.util.concurrent.atomic.AtomicReference<Throwable> unexpected =
                new java.util.concurrent.atomic.AtomicReference<>();
        Thread thread = new Thread(() -> {
            try { task.run(); } catch (Throwable error) { unexpected.set(error); }
        });
        thread.start();
        thread.join(5000);
        assertFalse("后台任务不能阻塞", thread.isAlive());
        assertNull("数据库异常必须走结果回调", unexpected.get());
    }

    private static final class Result implements ShiftRepository.RepositoryCallback {
        int calls;
        boolean success;
        String error;
        Thread thread;
        @Override public void onSuccess() {
            calls++;
            success = true;
            thread = Thread.currentThread();
        }
        @Override public void onError(String message) {
            calls++;
            error = message;
            thread = Thread.currentThread();
        }
    }
}
