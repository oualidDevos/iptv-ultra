package ultra.desktop

import ultra.app.Words
import ultra.app.tr

/** Texts that only the computer app has. The others come from the Android app. */
internal val more: Map<String, Pair<String, String>> = mapOf(
    "Search in this list" to ("Chercher dans cette liste" to "البحث في هذه القائمة"),
    "Press the star of a channel to keep it here." to ("Appuyez sur l'étoile d'une chaîne pour la garder ici." to "اضغط نجمة القناة للاحتفاظ بها هنا."),
    "Press the star on its page to keep it here." to ("Appuyez sur l'étoile de sa page pour le garder ici." to "اضغط النجمة في صفحته للاحتفاظ به هنا."),
    "Find a category" to ("Chercher une catégorie" to "البحث عن فئة"),
    "Backup file" to ("Fichier de sauvegarde" to "ملف نسخة احتياطية"),
    "Bring everything from the app on your phone: there, open Settings, then Save a backup, and send the file to this computer." to ("Récupérez tout depuis l'application de votre téléphone : ouvrez-y Réglages, puis Enregistrer une sauvegarde, et envoyez le fichier à cet ordinateur." to "انقل كل شيء من التطبيق على هاتفك: افتح الإعدادات هناك ثم احفظ نسخة احتياطية، وأرسل الملف إلى هذا الحاسوب."),
    "The video player could not start." to ("Le lecteur vidéo n'a pas pu démarrer." to "تعذّر تشغيل مشغّل الفيديو."),
    "Double-click the picture for full screen." to ("Double-cliquez sur l'image pour le plein écran." to "انقر نقرًا مزدوجًا على الصورة لملء الشاشة."),
    "Keyboard" to ("Clavier" to "لوحة المفاتيح"),
    "Space: pause.  F: full screen.  Esc: back.  M: mute." to ("Espace : pause.  F : plein écran.  Échap : retour.  M : muet." to "المسافة: إيقاف مؤقت.  F: ملء الشاشة.  Esc: رجوع.  M: كتم."),
    "Left and right: 10 seconds.  Up and down: change channel, or volume in a movie.  Numbers: go to a channel." to ("Gauche et droite : 10 secondes.  Haut et bas : changer de chaîne, ou volume dans un film.  Chiffres : aller à une chaîne." to "اليسار واليمين: 10 ثوانٍ.  الأعلى والأسفل: تغيير القناة، أو الصوت في الفيلم.  الأرقام: الانتقال إلى قناة."),
    "Mute" to ("Couper le son" to "كتم الصوت"),
    "Unmute" to ("Remettre le son" to "إلغاء كتم الصوت"),
    "Leave full screen" to ("Quitter le plein écran" to "الخروج من ملء الشاشة"),
    "Checking the login" to ("Vérification du compte" to "جارٍ التحقق من الحساب"),
    "Opening a backup adds to what is here. Nothing is lost." to ("Ouvrir une sauvegarde complète ce que vous avez ici. Rien n'est perdu." to "فتح نسخة احتياطية يضيف إلى ما لديك هنا دون فقدان أي شيء."),
    "Unlock" to ("Déverrouiller" to "فتح القفل"),
)

/** The text in the language of the interface. */
fun t(english: String, vararg parts: Any?): String {
    val own = more[english] ?: return tr(english, *parts)
    val s = when (Words.code) { "fr" -> own.first; "ar" -> own.second; else -> english }
    return if (parts.isEmpty()) s else s.format(Words.locale, *parts)
}
