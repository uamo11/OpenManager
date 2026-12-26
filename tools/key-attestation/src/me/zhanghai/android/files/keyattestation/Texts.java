package me.zhanghai.android.files.keyattestation;

import java.util.Locale;

/** What the screen says, in the languages of the app. */
enum Texts {
    CHECKING("Asking the phone for a key…", "Pidiéndole una clave al teléfono…", "正在向手机请求密钥…", "Запрашиваем ключ у телефона…", "Pedindo uma chave ao telefone…", "Meminta kunci dari ponsel…", "Đang yêu cầu điện thoại tạo khóa…"),
    PASSES("This phone passes the check", "Este teléfono pasa la comprobación", "此手机通过检查", "Телефон прошёл проверку", "Este telefone passa na verificação", "Ponsel ini lolos pemeriksaan", "Điện thoại này đạt kiểm tra"),
    LOOK("There is something to look at", "Hay algo que mirar", "有需要注意的地方", "Есть на что обратить внимание", "Há algo a verificar", "Ada yang perlu diperhatikan", "Có điều cần xem lại"),
    FAILS("This phone does not pass the check", "Este teléfono no pasa la comprobación", "此手机未通过检查", "Телефон не прошёл проверку", "Este telefone não passa na verificação", "Ponsel ini tidak lolos pemeriksaan", "Điện thoại này không đạt kiểm tra"),
    ALL_GOOD("The hardware confirms it, with a key of Google that is not revoked.", "Lo confirma el hardware, con una clave de Google que no está revocada.", "由硬件确认，所用 Google 密钥未被吊销。", "Это подтверждает оборудование ключом Google, который не отозван.", "O hardware confirma, com uma chave do Google que não foi revogada.", "Dikonfirmasi perangkat keras, dengan kunci Google yang tidak dicabut.", "Phần cứng xác nhận, bằng khóa của Google chưa bị thu hồi."),
    NO_KEY("The phone could not certify a key", "El teléfono no pudo certificar una clave", "手机无法认证密钥", "Телефон не смог заверить ключ", "O telefone não conseguiu certificar uma chave", "Ponsel tidak dapat mengesahkan kunci", "Điện thoại không thể chứng thực khóa"),
    BOOTLOADER("Bootloader", "Bootloader", "引导加载程序", "Загрузчик", "Bootloader", "Bootloader", "Bootloader"),
    LOCKED("Locked", "Bloqueado", "已锁定", "Заблокирован", "Bloqueado", "Terkunci", "Đã khóa"),
    UNLOCKED("Unlocked", "Desbloqueado", "已解锁", "Разблокирован", "Desbloqueado", "Tidak terkunci", "Đã mở khóa"),
    NOT_SAID("The phone does not say it", "El teléfono no lo dice", "手机未提供", "Телефон не сообщает", "O telefone não informa", "Ponsel tidak menyebutkannya", "Điện thoại không cho biết"),
    BOOT_VERIFIED("The system is the one of the manufacturer, verified", "El sistema es el del fabricante, verificado", "系统为制造商原版，已验证", "Система от производителя, проверена", "O sistema é o do fabricante, verificado", "Sistem berasal dari pabrikan, terverifikasi", "Hệ thống của nhà sản xuất, đã xác minh"),
    BOOT_OWN("The system is signed with another key, not the one of the manufacturer", "El sistema está firmado con otra clave, no la del fabricante", "系统使用其他密钥签名，而非制造商的密钥", "Система подписана другим ключом, не производителя", "O sistema está assinado com outra chave, não a do fabricante", "Sistem ditandatangani kunci lain, bukan kunci pabrikan", "Hệ thống được ký bằng khóa khác, không phải của nhà sản xuất"),
    BOOT_UNVERIFIED("The system is not verified when it starts", "El sistema no se verifica al arrancar", "系统启动时未经验证", "Система не проверяется при запуске", "O sistema não é verificado ao iniciar", "Sistem tidak diverifikasi saat dimulai", "Hệ thống không được xác minh khi khởi động"),
    BOOT_FAILED("The verification of the system failed", "Falló la verificación del sistema", "系统验证失败", "Проверка системы не удалась", "A verificação do sistema falhou", "Verifikasi sistem gagal", "Xác minh hệ thống thất bại"),
    SECURITY("Security level", "Nivel de seguridad", "安全级别", "Уровень защиты", "Nível de segurança", "Tingkat keamanan", "Mức bảo mật"),
    LEVEL_STRONGBOX("StrongBox, a chip only for keys", "StrongBox, un chip solo para claves", "StrongBox，专用密钥芯片", "StrongBox, отдельный чип для ключей", "StrongBox, um chip só para chaves", "StrongBox, chip khusus kunci", "StrongBox, chip chỉ dành cho khóa"),
    LEVEL_TEE("TEE, the secure area of the processor", "TEE, la zona segura del procesador", "TEE，处理器的安全区域", "TEE, защищённая область процессора", "TEE, a área segura do processador", "TEE, area aman prosesor", "TEE, vùng an toàn của bộ xử lý"),
    LEVEL_SOFTWARE("Software: the keys have no hardware behind", "Software: las claves no tienen hardware detrás", "软件：密钥没有硬件保护", "Программный: ключи не защищены оборудованием", "Software: as chaves não têm hardware por trás", "Perangkat lunak: kunci tidak dilindungi perangkat keras", "Phần mềm: khóa không có phần cứng bảo vệ"),
    NO_STRONGBOX("This phone has no StrongBox", "Este teléfono no tiene StrongBox", "此手机没有 StrongBox", "В этом телефоне нет StrongBox", "Este telefone não tem StrongBox", "Ponsel ini tidak memiliki StrongBox", "Điện thoại này không có StrongBox"),
    HAS_STRONGBOX("It also has StrongBox (below)", "También tiene StrongBox (más abajo)", "还具有 StrongBox（见下文）", "Есть и StrongBox (ниже)", "Também tem StrongBox (abaixo)", "Juga memiliki StrongBox (di bawah)", "Cũng có StrongBox (bên dưới)"),
    CHAIN("Certificates", "Certificados", "证书", "Сертификаты", "Certificados", "Sertifikat", "Chứng chỉ"),
    CHAIN_GOOGLE("They reach the root of Google", "Llegan hasta la raíz de Google", "可追溯到 Google 根证书", "Ведут к корню Google", "Chegam até a raiz do Google", "Sampai ke akar Google", "Dẫn tới gốc của Google"),
    CHAIN_SAMSUNG("They reach the root of Samsung Knox", "Llegan hasta la raíz de Samsung Knox", "可追溯到 Samsung Knox 根证书", "Ведут к корню Samsung Knox", "Chegam até a raiz do Samsung Knox", "Sampai ke akar Samsung Knox", "Dẫn tới gốc của Samsung Knox"),
    CHAIN_SOFTWARE("The root is the public one of Android: anybody can sign with it", "La raíz es la pública de Android: cualquiera puede firmar con ella", "根证书是 Android 公开的：任何人都能用它签名", "Корень — общедоступный из Android: им может подписать кто угодно", "A raiz é a pública do Android: qualquer um pode assinar com ela", "Akarnya milik publik Android: siapa pun dapat menandatangani dengannya", "Gốc là khóa công khai của Android: ai cũng có thể ký bằng nó"),
    CHAIN_UNKNOWN("The root is not a known one", "La raíz no es una conocida", "根证书未知", "Корень неизвестен", "A raiz não é conhecida", "Akarnya tidak dikenal", "Gốc không xác định"),
    CHAIN_BROKEN("Some certificate is not signed by the next one: the result is not genuine", "Algún certificado no está firmado por el siguiente: el resultado no es auténtico", "某个证书未由下一个证书签名：结果不真实", "Один из сертификатов не подписан следующим: результат не подлинный", "Algum certificado não está assinado pelo seguinte: o resultado não é autêntico", "Ada sertifikat yang tidak ditandatangani berikutnya: hasilnya tidak asli", "Có chứng chỉ không được chứng chỉ kế tiếp ký: kết quả không xác thực"),
    CHAIN_MISPLACED("The answer of the hardware is not in the certificate of the key: it can be forged", "La respuesta del hardware no está en el certificado de la clave: puede ser falsa", "硬件的应答不在密钥证书中：可能是伪造的", "Ответ оборудования не в сертификате ключа: он может быть подделан", "A resposta do hardware não está no certificado da chave: pode ser falsa", "Jawaban perangkat keras tidak ada di sertifikat kunci: bisa dipalsukan", "Câu trả lời của phần cứng không nằm trong chứng chỉ của khóa: có thể là giả"),
    CHAIN_EXPIRED("Some certificate has expired", "Algún certificado está caducado", "某个证书已过期", "Срок одного из сертификатов истёк", "Algum certificado está vencido", "Ada sertifikat yang kedaluwarsa", "Có chứng chỉ đã hết hạn"),
    KEYS_REMOTE("Keys renewed over the network (RKP)", "Claves renovadas por la red (RKP)", "通过网络更新的密钥 (RKP)", "Ключи обновляются по сети (RKP)", "Chaves renovadas pela rede (RKP)", "Kunci diperbarui lewat jaringan (RKP)", "Khóa được gia hạn qua mạng (RKP)"),
    KEYS_FACTORY("Keys put in the factory (keybox)", "Claves puestas en fábrica (keybox)", "出厂内置密钥 (keybox)", "Ключи записаны на заводе (keybox)", "Chaves colocadas na fábrica (keybox)", "Kunci dari pabrik (keybox)", "Khóa cài tại nhà máy (keybox)"),
    REVOCATION("Revocation", "Revocación", "吊销状态", "Отзыв ключей", "Revogação", "Pencabutan", "Thu hồi"),
    NOT_REVOKED("Google has not revoked the keys of this phone", "Google no ha revocado las claves de este teléfono", "Google 未吊销此手机的密钥", "Google не отзывал ключи этого телефона", "O Google não revogou as chaves deste telefone", "Google tidak mencabut kunci ponsel ini", "Google chưa thu hồi khóa của điện thoại này"),
    REVOKED("Google revoked a key of this phone: the apps that ask for strong integrity reject it", "Google revocó una clave de este teléfono: las apps que piden integridad fuerte lo rechazan", "Google 已吊销此手机的一个密钥：要求强完整性的应用会拒绝它", "Google отозвал ключ этого телефона: приложения со строгой проверкой его отклоняют", "O Google revogou uma chave deste telefone: os apps que pedem integridade forte o rejeitam", "Google mencabut kunci ponsel ini: aplikasi yang meminta integritas kuat menolaknya", "Google đã thu hồi một khóa của điện thoại này: ứng dụng yêu cầu toàn vẹn mạnh sẽ từ chối"),
    LIST("List of Google of %1$s, with %2$s keys", "Lista de Google del %1$s, con %2$s claves", "Google 列表（%1$s），共 %2$s 个密钥", "Список Google от %1$s, ключей: %2$s", "Lista do Google de %1$s, com %2$s chaves", "Daftar Google tanggal %1$s, berisi %2$s kunci", "Danh sách của Google ngày %1$s, có %2$s khóa"),
    CHALLENGE_WRONG("The answer is not for the question that was asked: it is copied from another time", "La respuesta no es a la pregunta que se hizo: está copiada de otra vez", "应答与所提问题不符：是从别处复制的", "Ответ не на заданный вопрос: он скопирован", "A resposta não é da pergunta feita: foi copiada de outra vez", "Jawabannya bukan untuk pertanyaan yang diajukan: disalin dari waktu lain", "Câu trả lời không đúng câu hỏi đã đặt: được sao chép từ lần khác"),
    UNREADABLE("What the hardware answered could not be read", "No se pudo leer lo que respondió el hardware", "无法读取硬件的应答", "Не удалось прочитать ответ оборудования", "Não foi possível ler o que o hardware respondeu", "Jawaban perangkat keras tidak dapat dibaca", "Không đọc được câu trả lời của phần cứng"),
    DETAILS("What the hardware says", "Lo que dice el hardware", "硬件提供的信息", "Что сообщает оборудование", "O que o hardware diz", "Yang disampaikan perangkat keras", "Phần cứng cho biết"),
    PATCH_SYSTEM("System patch", "Parche del sistema", "系统补丁", "Патч системы", "Patch do sistema", "Patch sistem", "Bản vá hệ thống"),
    PATCH_VENDOR("Manufacturer patch", "Parche del fabricante", "厂商补丁", "Патч производителя", "Patch do fabricante", "Patch pabrikan", "Bản vá nhà sản xuất"),
    PATCH_BOOT("Boot patch", "Parche de arranque", "引导补丁", "Патч загрузки", "Patch de inicialização", "Patch boot", "Bản vá khởi động"),
    BOOT_KEY("Key of the system", "Clave del sistema", "系统密钥", "Ключ системы", "Chave do sistema", "Kunci sistem", "Khóa hệ thống"),
    BOOT_HASH("Hash of the system", "Hash del sistema", "系统哈希", "Хеш системы", "Hash do sistema", "Hash sistem", "Hash hệ thống"),
    SERIAL("Serial number", "Número de serie", "序列号", "Серийный номер", "Número de série", "Nomor seri", "Số sê-ri"),
    VALID("Valid", "Válido", "有效期", "Действителен", "Válido", "Berlaku", "Hiệu lực"),
    KEY_CERTIFICATE("Key of this check", "Clave de esta comprobación", "本次检查的密钥", "Ключ этой проверки", "Chave desta verificação", "Kunci pemeriksaan ini", "Khóa của lần kiểm tra này"),
    REVOKED_MARK("REVOKED", "REVOCADO", "已吊销", "ОТОЗВАН", "REVOGADO", "DICABUT", "ĐÃ THU HỒI"),
    NOTE("With root, another app can change this result. It is only a proof when a server checks it.", "Con root, otra app puede cambiar este resultado. Solo es una prueba cuando lo comprueba un servidor.", "有 root 权限时，其他应用可以更改此结果。只有由服务器检查时才能作为证明。", "С root другое приложение может изменить этот результат. Доказательством он служит, только когда его проверяет сервер.", "Com root, outro app pode mudar este resultado. Só é uma prova quando um servidor o verifica.", "Dengan root, aplikasi lain dapat mengubah hasil ini. Hanya menjadi bukti bila diperiksa server.", "Với root, ứng dụng khác có thể thay đổi kết quả này. Nó chỉ là bằng chứng khi máy chủ kiểm tra."),
    AGAIN("Check again", "Comprobar de nuevo", "重新检查", "Проверить снова", "Verificar de novo", "Periksa lagi", "Kiểm tra lại"),
    SAVE("Save the result", "Guardar el resultado", "保存结果", "Сохранить результат", "Salvar o resultado", "Simpan hasil", "Lưu kết quả"),
    UPDATE("Update the list", "Actualizar la lista", "更新列表", "Обновить список", "Atualizar a lista", "Perbarui daftar", "Cập nhật danh sách"),
    UPDATED("The list of Google is up to date", "La lista de Google está al día", "Google 列表已是最新", "Список Google обновлён", "A lista do Google está atualizada", "Daftar Google sudah terbaru", "Danh sách của Google đã cập nhật");

    /** English, Spanish, Chinese, Russian, Portuguese, Indonesian and Vietnamese. */
    private final String[] texts;

    Texts(String... texts) {
        this.texts = texts;
    }

    String in(Locale locale) {
        switch (locale.getLanguage()) {
            case "es": return texts[1];
            case "zh": return texts[2];
            case "ru": return texts[3];
            case "pt": return texts[4];
            case "in":
            case "id": return texts[5];
            case "vi": return texts[6];
            default: return texts[0];
        }
    }

    /** For the tests. */
    int count() {
        return texts.length;
    }
}
