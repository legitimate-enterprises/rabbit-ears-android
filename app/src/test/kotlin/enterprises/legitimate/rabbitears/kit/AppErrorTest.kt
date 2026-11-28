package enterprises.legitimate.rabbitears.kit

import java.io.IOException
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class AppErrorTest {
    @Test
    fun anErrorNotWrittenForPeopleSaysSomethingWentWrong() {
        val decoding = SerializationException("Unexpected JSON token at offset 0: Expected '{'")
        assertEquals("Something went wrong.", AppError.from(decoding).message)
        assertSame(AppError.Unreachable, AppError.from(IOException("timeout")))
    }

    @Test
    fun theAccountBoardsNameABareHostAndTheCurrentPassword() {
        assertEquals(
            "Enter a server address, such as media.example.com.",
            AppError.BadServer.message,
        )
        assertEquals("The current password is wrong.", AppError.WrongPassword.message)
    }
}
