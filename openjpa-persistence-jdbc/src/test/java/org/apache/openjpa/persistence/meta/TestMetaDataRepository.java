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

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.openjpa.enhance.PCRegistry;
import org.apache.openjpa.meta.ClassMetaData;
import org.apache.openjpa.meta.MetaDataRepository;
import org.apache.openjpa.meta.QueryMetaData;
import org.apache.openjpa.persistence.OpenJPAEntityManagerFactorySPI;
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
