package de.clio.features.bookOverview.deleteBook

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.clio.core.strings.R as StringsR

@Composable
internal fun DeleteBookDialog(
  viewState: DeleteBookViewState,
  onDismiss: () -> Unit,
  onConfirmDeletion: () -> Unit,
) {
  val title = stringResource(StringsR.string.book_remove_from_library_dialog_title)
  val message = stringResource(StringsR.string.book_remove_from_library_dialog_message, viewState.count)

  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Text(title)
    },
    confirmButton = {
      Button(
        onClick = onConfirmDeletion,
        colors = ButtonDefaults.buttonColors(
          containerColor = MaterialTheme.colorScheme.errorContainer,
          contentColor = MaterialTheme.colorScheme.error,
        ),
      ) {
        Text(stringResource(id = StringsR.string.common_action_remove))
      }
    },
    dismissButton = {
      TextButton(
        onClick = onDismiss,
      ) {
        Text(stringResource(id = StringsR.string.common_dialog_cancel))
      }
    },
    text = {
      Column {
        Text(message)

        if (viewState.count == 1) {
          Spacer(modifier = Modifier.heightIn(8.dp))
          Text(viewState.fileToDelete, style = MaterialTheme.typography.bodyLarge)
        }
      }
    },
  )
}
