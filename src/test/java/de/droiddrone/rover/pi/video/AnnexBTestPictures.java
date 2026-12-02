package de.droiddrone.rover.pi.video;

/** AnnexBTest's made-up H.264 pictures for the tests of other packages. */
public final class AnnexBTestPictures {
    private AnnexBTestPictures() {}

    /** SPS, PPS and an IDR slice: a key frame with its parameter sets. */
    public static byte[] key() {
        return AnnexBTest.au(AnnexBTest.SPS, AnnexBTest.PPS, AnnexBTest.IDR);
    }

    /** One plain slice. */
    public static byte[] plain() {
        return AnnexBTest.au(AnnexBTest.P1);
    }
}
