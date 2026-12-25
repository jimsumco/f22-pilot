import com.android.apksig.*;import java.io.*;import java.security.*;import java.security.cert.*;import java.util.*;
public class Sign{public static void main(String[] a)throws Exception{KeyStore k=KeyStore.getInstance("PKCS12");char[] p="android".toCharArray();k.load(new FileInputStream(a[2]),p);
var c=new ApkSigner.SignerConfig.Builder("f22",(PrivateKey)k.getKey("f22",p),List.of((X509Certificate)k.getCertificate("f22"))).build();
new ApkSigner.Builder(List.of(c)).setInputApk(new File(a[0])).setOutputApk(new File(a[1])).setMinSdkVersion(29).build().sign();
var r=new ApkVerifier.Builder(new File(a[1])).build().verify();System.out.println("verified="+r.isVerified()+" v2="+r.isVerifiedUsingV2Scheme()+" v3="+r.isVerifiedUsingV3Scheme()+" "+r.getErrors());}}
