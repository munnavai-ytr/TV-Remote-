package com.example.nexremote.domain.model

data class ImeInputState(
  val isImeSessionReady: Boolean = false,
  val isFieldFocused: Boolean = false,
  val imeCounter: Int = 0,
  val fieldCounter: Int = 0,
  val currentText: String = "",
  val selectionStart: Int = 0,
  val selectionEnd: Int = 0,
  val activeAppPackage: String? = null,
  val fieldLabel: String? = null,
)
