package com.michaelp.doable

import com.michaelp.doable.sync.Person
import org.junit.Assert.assertEquals
import org.junit.Test

class PersonTest {
    @Test
    fun parsesUsersFromServer() {
        val people = Person.parse("""[{"id":"a1","name":"Anna"},{"id":"b2","name":""},{"name":"no id"}]""")
        assertEquals(listOf(Person("a1", "Anna"), Person("b2", "")), people)
        assertEquals("A", people[0].initial)
        assertEquals("?", people[1].initial)
    }

    @Test
    fun badInputGivesNobody() {
        assertEquals(emptyList<Person>(), Person.parse(null))
        assertEquals(emptyList<Person>(), Person.parse("not json"))
        assertEquals(emptyList<Person>(), Person.parse("""{"id":"x"}"""))
    }
}
