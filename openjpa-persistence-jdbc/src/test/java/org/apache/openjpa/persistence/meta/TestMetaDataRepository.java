/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.openjpa.persistence.meta;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.openjpa.enhance.PCRegistry;
import org.apache.openjpa.jdbc.meta.ClassMapping;
import org.apache.openjpa.jdbc.meta.MappingRepository;
import org.apache.openjpa.meta.ClassMetaData;
import org.apache.openjpa.meta.MetaDataRepository;
import org.apache.openjpa.meta.QueryMetaData;
import org.apache.openjpa.persistence.OpenJPAEntityManagerFactorySPI;
import org.apache.openjpa.persistence.jdbc.annotations.Flat1;
import org.apache.openjpa.persistence.jdbc.annotations.Flat2;
import org.apache.openjpa.persistence.jdbc.query.domain.Game;
import org.apache.openjpa.persistence.jdbc.query.domain.IndoorGame;
import org.apache.openjpa.persistence.test.AbstractPersistenceTestCase;
import org.apache.openjpa.persistence.xmlmapping.entities.Customer;
import org.apache.openjpa.persistence.xmlmapping.entities.EAddress;
import org.apache.openjpa.persistence.xmlmapping.entities.Order;
import org.apache.openjpa.persistence.xmlmapping.xmlbindings.myaddress.Address;

public class TestMetaDataRepository extends AbstractPersistenceTestCase {
	private final String PU_NAME = "mdr-pu";
	private OpenJPAEntityManagerFactorySPI controlledEmf;

	@Override
	public void setUp() throws Exception {
		super.setUp();
	}

	@Override
	public void tearDown() throws Exception {
		try {
			closeEMF(controlledEmf);
			controlledEmf = null;
		} finally {
			super.tearDown();
		}
	}

	/**
	 * This method ensures that some of the basic MetaData is properly
	 * registered after creating an EMF.
	 */
	public void testPreloadBasic() {
		OpenJPAEntityManagerFactorySPI emf = null;
		try {
			emf = createNamedEMF(PU_NAME, "openjpa.MetaDataRepository",
					"Preload=true");
			MetaDataRepository mdr = emf.getConfiguration()
					.getMetaDataRepositoryInstance();

			// Check that there is cached metadata in the repo
			ClassMetaData metadata = mdr.getCachedMetaData(MdrTestEntity.class);
			assertNotNull(metadata);

			// Make sure that there is an alias registered
			// int numEntities =
			// mdr.getPersistentTypeNames(false,
			// AccessController.doPrivileged(J2DoPrivHelper.getContextClassLoaderAction())).size();
			Collection<String> aliases = mdr.getAliasNames();
			assertTrue(aliases.contains("MdrTestEntity"));

			// assertTrue(aliases.size() == numEntities);

			QueryMetaData query = mdr.getCachedQueryMetaData("query");
			assertNotNull(query);
		} finally {
			closeEMF(emf);
		}
	}

	public void testPreloadCleanUp() {
        OpenJPAEntityManagerFactorySPI emf = null;
        emf = createNamedEMF(PU_NAME, "openjpa.MetaDataRepository", "Preload=true");
        MetaDataRepository repo = emf.getConfiguration().getMetaDataRepositoryInstance();
        emf.createEntityManager();
        closeEMF(emf);
        assertFalse("The PCRegistry should no longer reference the MetaDataRepository.", PCRegistry
            .removeRegisterClassListener(repo));
    }

	public void testXmlMappingPreload() {
        OpenJPAEntityManagerFactorySPI emf = null;
        try {
            emf =
                createNamedEMF("test", "openjpa.MetaDataRepository", "Preload=true", Customer.class,
                    Customer.CustomerKey.class, Order.class, EAddress.class);
            MetaDataRepository mdr = emf.getConfiguration().getMetaDataRepositoryInstance();

            assertNotNull(mdr.getCachedXMLMetaData(Address.class));
            assertNull(mdr.getCachedXMLMetaData(Order.class));


        } finally {
            closeEMF(emf);
        }
    }

    public void testPreloadConfiguration() {
        OpenJPAEntityManagerFactorySPI emf = createNamedEMF(PU_NAME, "openjpa.MetaDataRepository", "preload=true");
        assertTrue(MetaDataRepository.needsPreload(emf.getConfiguration()));
        emf.close();

        emf = createNamedEMF(PU_NAME, "openjpa.MetaDataRepository", "Preload=true");
        assertTrue(MetaDataRepository.needsPreload(emf.getConfiguration()));
        emf.close();
    }

    public void testEmptyRegisteredClassesDoesNotAcquireRepositoryMonitor() throws Exception {
        MetaDataRepository repo = new MetaDataRepository();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            synchronized (repo) {
                Future<Class<?>[]> result = executor.submit(() -> processRegisteredClasses(repo));
                assertEquals(0, result.get(5, TimeUnit.SECONDS).length);
            }
        } finally {
            executor.shutdownNow();
        }
    }

    public void testPendingRegisteredClassesAcquireRepositoryMonitor() throws Exception {
        ControlledRepository repo = newControlledRepository(false, false);
        repo.register(MdrTestEntity.class);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        AtomicReference<Thread> worker = new AtomicReference<>();
        CountDownLatch started = new CountDownLatch(1);
        try {
            Future<Class<?>[]> result;
            synchronized (repo) {
                result = executor.submit(() -> {
                    worker.set(Thread.currentThread());
                    started.countDown();
                    return processRegisteredClasses(repo);
                });
                assertTrue(started.await(5, TimeUnit.SECONDS));
                assertBlocked(worker.get(), repo);
                assertEquals(0, repo.processed.get());
            }
            assertEquals(MdrTestEntity.class, result.get(5, TimeUnit.SECONDS)[0]);
            assertEquals(1, repo.processed.get());
            assertEquals(0, processRegisteredClasses(repo).length);
            assertEquals(1, repo.processed.get());
        } finally {
            executor.shutdownNow();
        }
    }

    public void testConcurrentRegistrationWaitsForProcessing() throws Exception {
        assertConcurrentProcessing(false);
    }

    public void testReentrantProcessingRemainsVisibleUntilOuterProcessingCompletes() throws Exception {
        assertConcurrentProcessing(true);
    }

    /*
     * Added a regression test for clear() during registration processing. It verifies
     * that clear() discards queued registrations without hiding the batch already in
     * flight: a second caller still waits for the repository monitor, and the empty-buffer
     * fast path resumes once processing finishes. No production code changed.
     */
    public void testClearDoesNotHideInFlightRegistrationProcessing() throws Exception {
        ControlledRepository repo = newControlledRepository(true, false);
        repo.disableLockingAsAfterPreload();
        repo.register(MdrTestEntity.class);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        AtomicReference<Thread> worker = new AtomicReference<>();
        CountDownLatch started = new CountDownLatch(1);
        try {
            Future<Class<?>[]> first = executor.submit(() -> processRegisteredClasses(repo));
            assertTrue(repo.processing.await(5, TimeUnit.SECONDS));

            // Clear a queued registration while the first batch is still in flight.
            repo.register(MdrTestEntity.class);
            repo.clear();

            Future<Class<?>[]> second = executor.submit(() -> {
                worker.set(Thread.currentThread());
                started.countDown();
                return processRegisteredClasses(repo);
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertBlocked(worker.get(), repo);
            repo.release.countDown();

            assertEquals(Collections.singletonList(MdrTestEntity.class), Arrays.asList(first.get(5, TimeUnit.SECONDS)));
            assertEquals(0, second.get(5, TimeUnit.SECONDS).length);
            assertEquals(1, repo.processed.get());

            synchronized (repo) {
                Future<Class<?>[]> result = executor.submit(() -> processRegisteredClasses(repo));
                assertEquals(0, result.get(5, TimeUnit.SECONDS).length);
            }
        } finally {
            repo.release.countDown();
            executor.shutdownNow();
        }
    }

    public void testProcessingFailureReleasesFastPathAndAllowsLaterRegistration() throws Exception {
        ControlledRepository repo = newControlledRepository(false, false);
        repo.failFirst = true;
        repo.register(MdrTestEntity.class);
        try {
            processRegisteredClasses(repo);
            fail("Expected registration processing to fail");
        } catch (InvocationTargetException e) {
            assertEquals("deliberate test failure", e.getCause().getMessage());
        }
        assertEquals(0, repo.processed.get());

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            synchronized (repo) {
                Future<Class<?>[]> result = executor.submit(() -> processRegisteredClasses(repo));
                assertEquals(0, result.get(5, TimeUnit.SECONDS).length);
            }
        } finally {
            executor.shutdownNow();
        }
        repo.register(MdrTestEntity.class);
        assertEquals(MdrTestEntity.class, processRegisteredClasses(repo)[0]);
        assertEquals(1, repo.processed.get());
    }

    public void testFailedRegistrationRetainsRepositoryLockUntilRetried() throws Exception {
        ControlledRepository repo = newControlledRepository(false, false, "openjpa.RetryClassRegistration", "true");
        repo.failNextProcessing = true;
        repo.register(MdrTestEntity.class);
        assertEquals(Collections.singletonList(MdrTestEntity.class), Arrays.asList(processRegisteredClasses(repo)));
        assertEquals(0, repo.processed.get());

        ExecutorService executor = Executors.newSingleThreadExecutor();
        AtomicReference<Thread> worker = new AtomicReference<>();
        CountDownLatch started = new CountDownLatch(1);
        try {
            Future<Class<?>[]> retry;
            synchronized (repo) {
                retry = executor.submit(() -> {
                    worker.set(Thread.currentThread());
                    started.countDown();
                    return processRegisteredClasses(repo);
                });
                assertTrue(started.await(5, TimeUnit.SECONDS));
                assertBlocked(worker.get(), repo);
                assertEquals(0, repo.processed.get());
            }
            assertEquals(Collections.singletonList(MdrTestEntity.class), Arrays.asList(retry.get(5, TimeUnit.SECONDS)));
            assertEquals(1, repo.processed.get());

            synchronized (repo) {
                Future<Class<?>[]> result = executor.submit(() -> processRegisteredClasses(repo));
                assertEquals(0, result.get(5, TimeUnit.SECONDS).length);
            }
        } finally {
            executor.shutdownNow();
        }
    }

    public void testRegisteredClassIsProcessedByConfiguredRepository() throws Exception {
        OpenJPAEntityManagerFactorySPI emf = createNamedEMF(PU_NAME, "openjpa.MetaDataRepository", "Preload=true");
        try {
            MetaDataRepository repo = emf.getConfiguration().getMetaDataRepositoryInstance();
            repo.register(MdrTestEntity.class);
            Class<?>[] processed = processRegisteredClasses(repo);
            assertTrue(Arrays.asList(processed).contains(MdrTestEntity.class));
            assertNotNull(repo.getCachedMetaData(MdrTestEntity.class));
        } finally {
            closeEMF(emf);
        }
    }

    /**
     * Production configuration (Preload=true): once preload has processed every listed type, the
     * subclass lookups that dominated the blocked-thread samples must not take the idle repository
     * monitor. Both caches are warmed first, so the worker exercises the steady-state query path.
     */
    public void testSubclassMappingLookupsSkipIdleMonitorAfterPreload() throws Exception {
        OpenJPAEntityManagerFactorySPI emf = createNamedEMF("test", Flat1.class, Flat2.class,
            Game.class, IndoorGame.class, "openjpa.MetaDataRepository", "Preload=true");
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            MappingRepository repo = (MappingRepository) emf.getConfiguration().getMetaDataRepositoryInstance();
            ClassMapping flat = (ClassMapping) repo.getCachedMetaData(Flat1.class);
            ClassMapping tpc = (ClassMapping) repo.getCachedMetaData(Game.class);
            assertNotNull("Flat1 should have been preloaded", flat);
            assertNotNull("Game should have been preloaded", tpc);
            assertSubclassMappings(flat, Flat2.class, Flat1.class);
            assertSubclassMappings(tpc, null, Game.class, IndoorGame.class);

            synchronized (repo) {
                assertSubclassMappings(getWithoutMonitor(executor, flat::getJoinablePCSubclassMappings, repo,
                    "getJoinablePCSubclassMappings()"), Flat2.class);
                assertSubclassMappings(getWithoutMonitor(executor, tpc::getIndependentAssignableMappings, repo,
                    "getIndependentAssignableMappings()"), Game.class, IndoorGame.class);
            }
        } finally {
            shutdown(executor);
            closeEMF(emf);
        }
    }

    /**
     * A subclass whose class is first initialized after its base mapping's subclass caches are warm
     * reaches the repository only through the PCRegistry callback. Preload=true cannot produce this:
     * preload initializes every listed type and later registrations of unlisted types are filtered.
     * The hierarchies are loaded by a private class loader so no other test in this JVM can have
     * initialized the subclasses already. While a registration is pending, each lookup must wait for
     * the repository monitor instead of returning its stale cache; the old fully synchronized
     * implementation passes this test, whereas a fast path that skipped pending work would not.
     */
    public void testSubclassMappingLookupsWaitForAndRefreshOnLateRegistration() throws Exception {
        OpenJPAEntityManagerFactorySPI emf = createNamedEMF("test", Flat1.class, Flat2.class,
            Game.class, IndoorGame.class);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            // Creating a broker registers the repository as a PCRegistry listener.
            emf.createEntityManager().close();
            MappingRepository repo = (MappingRepository) emf.getConfiguration().getMetaDataRepositoryInstance();
            ClassLoader loader = new IsolatingClassLoader(getClass().getClassLoader(),
                Flat1.class, Flat2.class, Game.class, IndoorGame.class);
            ClassMapping flat = repo.getMapping(initialize(Flat1.class, loader), loader, true);
            ClassMapping tpc = repo.getMapping(initialize(Game.class, loader), loader, true);
            assertSubclassMappings(flat, null, flat.getDescribedType());
            assertSubclassMappings(tpc, null, tpc.getDescribedType());

            Class<?> flatSub = initialize(Flat2.class, loader);
            assertSubclassMappings(getAfterPendingRegistration(executor, flat::getJoinablePCSubclassMappings, repo),
                flatSub);

            Class<?> tpcSub = initialize(IndoorGame.class, loader);
            assertSubclassMappings(getAfterPendingRegistration(executor, tpc::getIndependentAssignableMappings, repo),
                tpc.getDescribedType(), tpcSub);
            assertSubclassMappings(flat, flatSub, flat.getDescribedType());
        } finally {
            shutdown(executor);
            closeEMF(emf);
        }
    }

    private static void assertSubclassMappings(ClassMapping base, Class<?> joinable, Class<?>... independent) {
        assertSubclassMappings(base.getJoinablePCSubclassMappings(), joinable == null ? new Class<?>[0]
            : new Class<?>[] { joinable });
        assertSubclassMappings(base.getIndependentAssignableMappings(), independent);
    }

    private static void assertSubclassMappings(ClassMapping[] mappings, Class<?>... expected) {
        Class<?>[] actual = new Class<?>[mappings.length];
        for (int i = 0; i < mappings.length; i++) {
            actual[i] = mappings[i].getDescribedType();
        }
        assertEquals(Arrays.asList(expected), Arrays.asList(actual));
    }

    private static Class<?> initialize(Class<?> type, ClassLoader loader) throws ClassNotFoundException {
        Class<?> cls = Class.forName(type.getName(), true, loader);
        assertSame("The class must come from the isolating loader", loader, cls.getClassLoader());
        return cls;
    }

    private static <T> T getWithoutMonitor(ExecutorService executor, Callable<T> lookup, Object monitor,
        String description) throws Exception {
        AtomicReference<Thread> worker = new AtomicReference<>();
        Future<T> result = executor.submit(() -> {
            worker.set(Thread.currentThread());
            return lookup.call();
        });
        try {
            return result.get(5, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            fail(description + " did not complete while the test held the idle repository monitor. "
                + describeThread(worker.get(), monitor));
            return null;
        }
    }

    private <T> T getAfterPendingRegistration(ExecutorService executor, Callable<T> lookup, Object monitor)
        throws Exception {
        AtomicReference<Thread> worker = new AtomicReference<>();
        CountDownLatch started = new CountDownLatch(1);
        Future<T> result;
        synchronized (monitor) {
            result = executor.submit(() -> {
                worker.set(Thread.currentThread());
                started.countDown();
                return lookup.call();
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertBlocked(worker.get(), monitor);
        }
        return result.get(5, TimeUnit.SECONDS);
    }

    private static String describeThread(Thread thread, Object monitor) {
        if (thread == null) {
            return "The worker never started.";
        }
        ThreadInfo info = ManagementFactory.getThreadMXBean().getThreadInfo(thread.getId(), Integer.MAX_VALUE);
        if (info == null) {
            return "Worker state: " + thread.getState();
        }
        StringBuilder buf = new StringBuilder("Worker state: ").append(info.getThreadState());
        if (info.getLockInfo() != null) {
            buf.append(", waiting on ").append(info.getLockInfo())
                .append(info.getLockInfo().getIdentityHashCode() == System.identityHashCode(monitor)
                    ? " (the repository monitor)" : "");
        }
        for (StackTraceElement element : info.getStackTrace()) {
            buf.append(System.lineSeparator()).append("\tat ").append(element);
        }
        return buf.toString();
    }

    private static void shutdown(ExecutorService executor) throws InterruptedException {
        executor.shutdownNow();
        assertTrue("The lookup worker did not stop", executor.awaitTermination(5, TimeUnit.SECONDS));
    }

    /**
     * Defines its own copies of the given (enhanced) classes and delegates everything else.
     */
    private static class IsolatingClassLoader extends ClassLoader {
        private final Set<String> names = new HashSet<>();

        private IsolatingClassLoader(ClassLoader parent, Class<?>... types) {
            super(parent);
            for (Class<?> type : types) {
                names.add(type.getName());
            }
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!names.contains(name)) {
                return super.loadClass(name, resolve);
            }
            synchronized (getClassLoadingLock(name)) {
                Class<?> cls = findLoadedClass(name);
                if (cls == null) {
                    byte[] bytes = readClass(name);
                    cls = defineClass(name, bytes, 0, bytes.length);
                }
                if (resolve) {
                    resolveClass(cls);
                }
                return cls;
            }
        }

        private byte[] readClass(String name) throws ClassNotFoundException {
            try (InputStream in = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                if (in == null) {
                    throw new ClassNotFoundException(name);
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) != -1;) {
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            } catch (IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }

    private void assertConcurrentProcessing(boolean reenter) throws Exception {
        ControlledRepository repo = newControlledRepository(true, reenter);
        repo.register(MdrTestEntity.class);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        AtomicReference<Thread> worker = new AtomicReference<>();
        CountDownLatch started = new CountDownLatch(1);
        try {
            Future<Class<?>[]> first = executor.submit(() -> processRegisteredClasses(repo));
            assertTrue(repo.processing.await(5, TimeUnit.SECONDS));
            if (!reenter) {
                repo.register(MdrTestEntity.class);
            }
            Future<Class<?>[]> second = executor.submit(() -> {
                worker.set(Thread.currentThread());
                started.countDown();
                return processRegisteredClasses(repo);
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertBlocked(worker.get(), repo);
            // The reentrant call completes real processing before the outer call blocks.
            assertEquals(reenter ? 1 : 0, repo.processed.get());
            repo.release.countDown();
            assertEquals(MdrTestEntity.class, first.get(5, TimeUnit.SECONDS)[0]);
            Class<?>[] secondResult = second.get(5, TimeUnit.SECONDS);
            assertEquals(reenter ? 0 : 1, secondResult.length);
            if (!reenter) {
                assertEquals(MdrTestEntity.class, secondResult[0]);
            }
            assertEquals(2, repo.processed.get());
            assertEquals(0, processRegisteredClasses(repo).length);
            assertEquals(2, repo.processed.get());
        } finally {
            repo.release.countDown();
            executor.shutdownNow();
        }
    }

    private ControlledRepository newControlledRepository(boolean block, boolean reenter, Object... properties) {
        controlledEmf = createNamedEMF(PU_NAME, properties);
        assertTrue(PCRegistry.isRegistered(MdrTestEntity.class));
        ControlledRepository repo = new ControlledRepository(block, reenter);
        // Real processing of registered classes needs the configuration and metadata factory.
        repo.setConfiguration(controlledEmf.getConfiguration());
        repo.endConfiguration();
        return repo;
    }

    private static Class<?>[] processRegisteredClasses(MetaDataRepository repo) throws Exception {
        Method method = MetaDataRepository.class
            .getDeclaredMethod("processRegisteredClasses", ClassLoader.class);
        method.setAccessible(true);
        return (Class<?>[]) method.invoke(repo, TestMetaDataRepository.class.getClassLoader());
    }

    private void assertBlocked(Thread thread, Object monitor) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (thread.getState() != Thread.State.BLOCKED && thread.isAlive() && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
        assertEquals("Expected the worker to wait for the repository monitor", Thread.State.BLOCKED, thread.getState());
        ThreadInfo info = ManagementFactory.getThreadMXBean().getThreadInfo(thread.getId());
        assertNotNull(info);
        assertNotNull(info.getLockInfo());
        assertEquals(System.identityHashCode(monitor), info.getLockInfo().getIdentityHashCode());
    }

    private static class ControlledRepository extends MetaDataRepository {
        private final CountDownLatch processing = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicInteger calls = new AtomicInteger();
        private final AtomicInteger processed = new AtomicInteger();
        private final ThreadLocal<Boolean> registering = new ThreadLocal<>();
        private final boolean block;
        private final boolean reenter;
        private boolean failFirst;
        private boolean failNextProcessing;

        private ControlledRepository(boolean block, boolean reenter) {
            this.block = block;
            this.reenter = reenter;
        }

        private void disableLockingAsAfterPreload() {
            _locking = false;
        }

        @Override
        public void register(Class<?> cls) {
            registering.set(Boolean.TRUE);
            try {
                super.register(cls);
            } finally {
                registering.remove();
            }
        }

        // Outside register(), this is only called as the final step of processing a registered class.
        @Override
        public void registerAlias(String alias, Class<?> cls) {
            boolean processingEntity = registering.get() == null && cls == MdrTestEntity.class;
            if (processingEntity && failNextProcessing) {
                failNextProcessing = false;
                throw new IllegalStateException("deliberate failure during class processing");
            }
            super.registerAlias(alias, cls);
            if (processingEntity) {
                processed.incrementAndGet();
            }
        }

        @Override
        public Set<String> getPersistentTypeNames(boolean devpath, ClassLoader envLoader) {
            if (calls.incrementAndGet() == 1) {
                if (failFirst) {
                    throw new IllegalStateException("deliberate test failure");
                }
                if (reenter) {
                    register(MdrTestEntity.class);
                    try {
                        processRegisteredClasses(this);
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                }
                if (block) {
                    processing.countDown();
                    try {
                        if (!release.await(5, TimeUnit.SECONDS)) {
                            throw new AssertionError("Timed out waiting to resume registration processing");
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(e);
                    }
                }
            }
            return Collections.singleton(MdrTestEntity.class.getName());
        }
    }
}
