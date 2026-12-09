package dev.lattice.edge.engine

import java.lang.reflect.Modifier

/**
 * Sets a process-global boolean flag on a class reached by name, via a Kotlin property setter, or a
 * static or instance field. Kept free of Android types so every outcome is JVM-testable (#148).
 */
object ReflectiveFlag {
    sealed interface Outcome {
        data object Set : Outcome
        data class MissingClass(val className: String) : Outcome
        data object MissingMember : Outcome
        data class Failed(val cause: Throwable) : Outcome
    }

    fun set(className: String, field: String, setter: String, on: Boolean): Outcome {
        val cls = try {
            Class.forName(className)
        } catch (e: ClassNotFoundException) {
            return Outcome.MissingClass(className)
        } catch (e: LinkageError) {
            return Outcome.Failed(e)
        }
        return try {
            val instance = runCatching { cls.getField("INSTANCE").get(null) }.getOrNull()
            val method = cls.methods.firstOrNull { it.name == setter && it.parameterTypes.size == 1 }
            if (method != null) {
                method.invoke(if (Modifier.isStatic(method.modifiers)) null else instance, on)
                return Outcome.Set
            }
            val f = runCatching { cls.getField(field) }.getOrNull()
                ?: runCatching { cls.getDeclaredField(field).also { it.isAccessible = true } }.getOrNull()
                ?: return Outcome.MissingMember
            f.set(if (Modifier.isStatic(f.modifiers)) null else instance, on)
            Outcome.Set
        } catch (e: Exception) {
            Outcome.Failed(e.cause ?: e)
        }
    }
}
