(() => {
  const button = document.querySelector("#copy-upi");
  const label = document.querySelector("#copy-label");
  const status = document.querySelector("#copy-status");
  const upi = document.querySelector("#upi-id");

  if (!button || !label || !status || !upi) return;

  async function copyUpiId() {
    const value = upi.textContent.trim();
    try {
      if (navigator.clipboard && window.isSecureContext) {
        await navigator.clipboard.writeText(value);
      } else {
        const field = document.createElement("textarea");
        field.value = value;
        field.setAttribute("readonly", "");
        field.style.position = "fixed";
        field.style.opacity = "0";
        document.body.append(field);
        field.select();
        const copied = document.execCommand("copy");
        field.remove();
        if (!copied) throw new Error("Clipboard unavailable");
      }
      label.textContent = "Copied";
      status.textContent = "UPI ID copied. Verify it in your payment app before confirming.";
      button.setAttribute("aria-label", "UPI ID copied");
    } catch {
      label.textContent = "Select ID";
      status.textContent = "Copy unavailable here. Select the UPI ID above to copy it manually.";
      button.setAttribute("aria-label", "Clipboard unavailable; select the UPI ID manually");
    }
    window.setTimeout(() => {
      label.textContent = "Copy";
      button.setAttribute("aria-label", "Copy UPI ID");
    }, 2200);
  }

  button.addEventListener("click", copyUpiId);
})();
