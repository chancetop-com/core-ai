import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URI
import java.util.*

/**
 * @author neo
 */
object DBMigration {
    fun loadProperties(propertyFile: File): Map<String, String> {
        if (!propertyFile.exists()) throw Error("$propertyFile does not exist")
        val properties = Properties()
        FileInputStream(propertyFile).use {
            properties.load(it)
        }
        return properties.map { (key, value) ->
            key as String to value as String
        }.toMap()
    }

    fun envOrNull(name: String): String? {
        return System.getenv(name)?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun resolveCredentials(url: String?, userValue: String?, passwordValue: String?): Pair<String?, String?> {
        if (userValue == "iam/gcloud") {
            val jdbcUrl = url ?: throw Error("flyway.url is required for iam/gcloud authentication")
            val dialect = """jdbc:(\w+)://.+""".toRegex().matchEntire(jdbcUrl)!!.groups[1]!!.value
            return iamUser(dialect) to iamAccessToken()
        }
        return userValue to passwordValue
    }

    fun sanitizeJdbcUrl(jdbcUrl: String): String {
        val withoutQuery = jdbcUrl.substringBefore('?')
        val schemeEnd = withoutQuery.indexOf("://")
        if (schemeEnd < 0) {
            return withoutQuery.substringAfterLast('@')
        }
        val afterScheme = withoutQuery.substring(schemeEnd + 3)
        val slashIndex = afterScheme.indexOf('/')
        val authority = if (slashIndex >= 0) afterScheme.substring(0, slashIndex) else afterScheme
        val path = if (slashIndex >= 0) afterScheme.substring(slashIndex) else ""
        val hostPort = authority.substringAfterLast('@')
        return "$hostPort$path"
    }

    fun withSystemProperties(overrides: Map<String, String>, block: () -> Unit) {
        if (overrides.isEmpty()) {
            block()
            return
        }
        val previous = overrides.keys.associateWith { System.getProperty(it) }
        overrides.forEach { (key, value) -> System.setProperty(key, value) }
        try {
            block()
        } finally {
            previous.forEach { (key, value) ->
                if (value == null) {
                    System.clearProperty(key)
                } else {
                    System.setProperty(key, value)
                }
            }
        }
    }

    // refer to core.framework.internal.db.cloud.GCloudAuthProvider
    fun iamUser(dialect: String): String {
        val email = metadata("email")
        if (dialect == "postgresql" && email.endsWith(".gserviceaccount.com")) {
            return email.substring(0, email.length - 20)   // remove ".gserviceaccount.com"
        } else if (dialect == "mysql") {
            val index = email.indexOf('@')
            return email.substring(0, index)
        } else {
            throw Error("unsupported gcloud iam user, dialect=${dialect}, email=${email}")
        }
    }

    fun iamAccessToken(): String {
        val tokenJSON = metadata("token")
        val regex = """\{"access_token":"([^"]*)",.*""".toRegex()
        return regex.matchEntire(tokenJSON)!!.groups[1]!!.value
    }

    private fun metadata(attribute: String): String {
        val conn = URI("http://169.254.169.254/computeMetadata/v1/instance/service-accounts/default/${attribute}").toURL().openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.setRequestProperty("Metadata-Flavor", "Google")
        conn.connectTimeout = 500
        conn.readTimeout = 1000
        val statusCode = conn.responseCode
        if (statusCode != 200) throw Error("failed to fetch gcloud iam metadata, status=${statusCode}")
        return conn.inputStream.bufferedReader().use { it.readText() }
    }
}
