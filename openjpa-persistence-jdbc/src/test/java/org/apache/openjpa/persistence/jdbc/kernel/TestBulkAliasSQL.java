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
package org.apache.openjpa.persistence.jdbc.kernel;

import jakarta.persistence.EntityManager;

import org.apache.openjpa.jdbc.conf.JDBCConfiguration;
import org.apache.openjpa.jdbc.sql.DBDictionary;
import org.apache.openjpa.persistence.jdbc.sqlcache.Address;
import org.apache.openjpa.persistence.jdbc.sqlcache.Person;
import org.apache.openjpa.persistence.test.SQLListenerTestCase;

/**
 * ESYNC-16200 A single-table bulk update or delete is issued directly, with its
 * conditions on the table alias, when the dictionary allows aliases in bulk
 * statements; and the columns a SET clause assigns to carry the alias only when
 * the dictionary allows that too.
 */
public class TestBulkAliasSQL extends SQLListenerTestCase {

    private DBDictionary dict;

    @Override
    public void setUp() throws Exception {
        super.setUp(CLEAR_TABLES, Person.class, Address.class);
        dict = ((JDBCConfiguration) emf.getConfiguration()).getDBDictionaryInstance();
        EntityManager em = emf.createEntityManager();
        em.getTransaction().begin();
        em.persist(new Person("A", "One", (short) 20, 2000));
        em.persist(new Person("B", "Two", (short) 30, 1990));
        em.persist(new Person("C", "Two", (short) 40, 1980));
        em.getTransaction().commit();
        em.close();
    }

    public void testBulkUpdate() {
        EntityManager em = emf.createEntityManager();
        em.getTransaction().begin();
        sql.clear();
        int n = em.createQuery("UPDATE Person p SET p.age = p.age + 1 WHERE p.lastName = :ln")
            .setParameter("ln", "Two")
            .executeUpdate();
        em.getTransaction().commit();
        em.close();

        assertEquals(2, n);
        assertEquals(1, sql.size());
        String s = sql.get(0).toUpperCase();
        if (dict.supportsSubselect && dict.allowsAliasInBulkClause) {
            assertFalse(s, s.contains(" IN ("));
            assertTrue(s, s.contains("T0.LASTNAME = "));
            assertTrue(s, s.contains("= (T0.AGE + ") || s.contains("= T0.AGE + "));
            assertEquals(s, dict.allowsAliasInUpdateTarget, s.contains("SET T0.AGE ="));
        }
        assertAges(20, 31, 41);
    }

    public void testBulkDelete() {
        EntityManager em = emf.createEntityManager();
        em.getTransaction().begin();
        sql.clear();
        int n = em.createQuery("DELETE FROM Person p WHERE p.lastName = :ln")
            .setParameter("ln", "Two")
            .executeUpdate();
        em.getTransaction().commit();
        em.close();

        assertEquals(2, n);
        assertEquals(1, sql.size());
        String s = sql.get(0).toUpperCase();
        if (dict.supportsSubselect && dict.allowsAliasInBulkClause) {
            assertFalse(s, s.contains(" IN ("));
            assertTrue(s, s.contains("T0.LASTNAME = "));
        }
        assertAges(20);
    }

    private void assertAges(int... ages) {
        EntityManager em = emf.createEntityManager();
        java.util.List<Short> got = em.createQuery("SELECT p.age FROM Person p ORDER BY p.age", Short.class)
            .getResultList();
        em.close();
        assertEquals(ages.length, got.size());
        for (int i = 0; i < ages.length; i++) {
            assertEquals(ages[i], got.get(i).intValue());
        }
    }

}
