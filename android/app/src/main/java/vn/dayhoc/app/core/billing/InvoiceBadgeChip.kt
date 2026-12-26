package vn.dayhoc.app.core.billing

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhChip
import vn.dayhoc.app.core.designsystem.DhChipStyle

private val DM = DateTimeFormatter.ofPattern("dd/MM")

/** Chip trạng thái hóa đơn ([invoiceBadge]) của phụ huynh (P03) và giáo viên (T10a); [paidOn] = ngày thu gần nhất nếu biết. */
@Composable
fun InvoiceBadgeChip(badge: InvoiceBadge, dueDate: String, paidOn: LocalDate? = null) {
    val due = parseDay(dueDate)?.let(DM::format) ?: dueDate
    val (text, style) = when (badge) {
        InvoiceBadge.Due -> stringResource(R.string.invoice_badge_due, due) to DhChipStyle.WarningFilled
        InvoiceBadge.Partial -> stringResource(R.string.invoice_badge_partial, due) to DhChipStyle.WarningFilled
        InvoiceBadge.Overdue -> stringResource(R.string.invoice_badge_overdue, due) to DhChipStyle.DangerFilled
        InvoiceBadge.Pending -> stringResource(R.string.invoice_badge_pending) to DhChipStyle.Filled
        InvoiceBadge.Paid -> (paidOn?.let { stringResource(R.string.invoice_badge_paid_on, DM.format(it)) } ?: stringResource(R.string.invoice_badge_paid)) to DhChipStyle.Success
        InvoiceBadge.Carried -> stringResource(R.string.invoice_badge_carried) to DhChipStyle.Outline
        InvoiceBadge.Void -> stringResource(R.string.invoice_badge_void) to DhChipStyle.Outline
    }
    DhChip(text, style = style)
}
