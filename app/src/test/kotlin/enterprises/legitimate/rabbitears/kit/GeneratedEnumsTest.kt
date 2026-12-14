package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import java.io.File
import java.net.JarURLConnection
import kotlinx.serialization.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every enum the generator writes keeps an unknown case, which `make generate` adds only while the
 * generator's `enumUnknownDefaultCase` is on, and decodes to it from a value it lacks.
 */
class GeneratedEnumsTest {
    private val json = Serializer.kotlinxSerializationJson
    private val loader = Thread.currentThread().contextClassLoader

    /** Every class of the generated models and APIs, nested ones included. */
    private fun generated(): List<Class<*>> =
        listOf("models", "apis").flatMap { pack ->
            val path = "enterprises/legitimate/rabbitears/api/$pack"
            loader.getResources(path).toList().flatMap { url ->
                val names =
                    if (url.protocol == "jar")
                        (url.openConnection() as JarURLConnection)
                            .jarFile
                            .entries()
                            .toList()
                            .map { it.name }
                            .filter { it.startsWith("$path/") }
                    else
                        File(url.toURI())
                            .walkTopDown()
                            .filter { it.isFile }
                            .map { "$path/${it.name}" }
                            .toList()
                names
                    .filter { it.endsWith(".class") }
                    .map {
                        Class.forName(it.removeSuffix(".class").replace('/', '.'), false, loader)
                    }
            }
        }

    private val enums
        get() = generated().filter { it.isEnum }

    private val unknown = "unknown_default_open_api"

    @Test
    fun everyGeneratedEnumHasItsUnknownCase() {
        val all = enums
        assertTrue("the scan found the generated enums", all.size > 50)
        val lacking = all.filter { type ->
            type.enumConstants.none { (it as Enum<*>).name == unknown }
        }
        assertEquals("enums without $unknown", emptyList<String>(), lacking.map { it.name })
    }

    @Test
    fun everyGeneratedModelEnumDecodesAValueItLacksToItsUnknownCase() {
        // An api enum is a request parameter; the server never sends one.
        for (type in enums.filter { ".api.models." in it.name }) {
            val serializer = json.serializersModule.serializer(type)
            val integer = type.enumConstants.any { it.value() is Int }
            val decoded = json.decodeFromString(serializer, if (integer) "987654" else "\"zz-new\"")
            assertEquals(type.name, unknown, (decoded as Enum<*>).name)
        }
    }

    @Test
    fun everyKnownCaseEncodesAsItsValue() {
        for (type in enums) {
            val serializer = json.serializersModule.serializer(type)
            for (constant in type.enumConstants.filter { (it as Enum<*>).name != unknown }) {
                val value = constant.value()
                val expected = if (value is Int) "$value" else "\"$value\""
                assertEquals(
                    "${type.name}.$constant",
                    expected,
                    json.encodeToString(serializer, constant),
                )
            }
        }
    }

    private fun Any.value() = javaClass.getMethod("getValue").invoke(this)
}
