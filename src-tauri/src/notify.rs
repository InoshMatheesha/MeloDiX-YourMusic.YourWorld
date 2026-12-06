//! Windows notifications (the toasts in the corner and the Action Center).
//!
//! Used for one thing: telling you about a new Melodix version while the window
//! is minimized or in the tray, where the update island cannot be seen.
//! Clicking the notification brings Melodix back.
//!
//! Windows only shows notifications for an app it knows: the installer's Start
//! menu shortcut carries our app id (media::APP_ID), and media::set_app_id()
//! gives this process the same id, so the toast is shown as "Melodix".

use std::sync::Mutex;
use windows::core::HSTRING;
use windows::Data::Xml::Dom::XmlDocument;
use windows::Foundation::TypedEventHandler;
use windows::UI::Notifications::{ToastNotification, ToastNotificationManager};

/// The last notification shown. Kept alive so its click still reaches us.
static LAST: Mutex<Option<ToastNotification>> = Mutex::new(None);

/// Text is placed inside XML, so the five special characters are escaped.
fn xml_escape(s: &str) -> String {
    s.replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
        .replace('\'', "&apos;")
}

/// Shows a notification with a title and one line of text. `on_click` runs
/// when it is clicked (on a Windows thread, not the main one).
pub fn show(title: &str, body: &str, on_click: impl Fn() + Send + Sync + 'static) -> windows::core::Result<()> {
    let xml = format!(
        "<toast activationType=\"foreground\" launch=\"melodix-update\">\
           <visual><binding template=\"ToastGeneric\">\
             <text>{}</text><text>{}</text>\
           </binding></visual>\
         </toast>",
        xml_escape(title),
        xml_escape(body)
    );
    let doc = XmlDocument::new()?;
    doc.LoadXml(&HSTRING::from(xml))?;
    let toast = ToastNotification::CreateToastNotification(&doc)?;
    toast.Activated(&TypedEventHandler::new(move |_, _| {
        on_click();
        Ok(())
    }))?;
    let notifier = ToastNotificationManager::CreateToastNotifierWithId(&HSTRING::from(crate::media::APP_ID))?;
    notifier.Show(&toast)?;
    *LAST.lock().unwrap() = Some(toast);
    Ok(())
}
