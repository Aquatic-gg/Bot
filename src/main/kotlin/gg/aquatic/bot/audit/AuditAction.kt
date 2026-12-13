package gg.aquatic.bot.audit

/** Dotted lower-case verb such as `product.create` or `license.set_status`. */
@JvmInline
value class AuditAction(val value: String) {
    init {
        require(value.length <= MAX_LENGTH && FORMAT.matches(value)) { "Audit action must look like 'product.create': '$value'" }
    }

    override fun toString(): String = value

    private companion object {
        const val MAX_LENGTH = 80
        val FORMAT = Regex("[a-z]+(\\.[a-z_]+)+")
    }
}
