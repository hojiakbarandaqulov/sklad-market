package org.example.enums;

public enum PriceType {
    /**
     * Aniq belgilangan narx. Masalan, price = 100000 bo'lsa, "100 000 UZS" ko'rsatiladi.
     * Sotuvchi shu mahsulot uchun aniq narx kiritadi. Chegirma qo'llanishi mumkin.
     */
    FIXED,

    /**
     * Boshlang'ich narx. Masalan, price = 100000 bo'lsa, "100 000 UZS dan" ko'rsatiladi.
     * Yakuniy narx mahsulot varianti, hajmi yoki boshqa shartlarga qarab kelishiladi.
     * Chegirma qo'llanishi mumkin.
     */
    FROM_PRICE,

    /**
     * Kelishiladigan narx. Frontendda "Kelishiladi" ko'rsatiladi.
     * Xaridor va sotuvchi narxni o'zaro kelishadi. Amaldagi savdo sozlamalarida
     * bu turga chegirma berilmaydi, hisoblangan chegirmali narx null qaytadi.
     */
    NEGOTIABLE;
}
