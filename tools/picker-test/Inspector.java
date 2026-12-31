package dev.cufiles.pickercheck;

import android.content.ContentResolver;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

final class Inspector {
    private static final int LIMIT = 64 * 1024;

    static void check(ContentResolver resolver, Uri uri, boolean tree, String filter, StringBuilder out) throws IOException {
        if (!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) throw new IOException("不是 content URI");
        if (tree && !DocumentsContract.isTreeUri(uri)) throw new IOException("未返回目录树 URI");
        Uri doc = tree ? DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri)) : uri;
        String name = null, mime = null;
        long size = -1;
        String warning = null;
        try (Cursor c = resolver.query(doc, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int s = c.getColumnIndex(OpenableColumns.SIZE);
                if (n>=0) name=c.getString(n);
                if (s>=0 && !c.isNull(s)) size=c.getLong(s);
            }
        } catch (RuntimeException e) { warning="元数据查询失败　"+e.getClass().getSimpleName(); }
        try { mime=resolver.getType(doc); } catch (RuntimeException ignored) { }
        out.append(name==null ? "未提供名称" : name);
        if (warning!=null) out.append("\n").append(warning);
        out.append("\n").append(mime==null ? "类型未知" : mime);
        if (tree) {
            Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri));
            try (Cursor c=resolver.query(children, new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},null,null,null)) {
                if (c==null) throw new IOException("目录查询未返回结果");
                int count=c.getCount();
                out.append("\n目录可读　共 ").append(count).append(" 项");
                int n=c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
                if (n>=0) {
                    for (int i=0; i<5 && c.moveToNext(); i++) out.append("\n · ").append(c.getString(n));
                    if (count>5) out.append("\n · …");
                }
            }
            return;
        }
        if (size >= 0) out.append("　").append(size).append(" 字节");
        long count=0;
        try (InputStream stream=resolver.openInputStream(uri)) {
            if (stream==null) throw new IOException("无法打开文件流");
            byte[] buffer=new byte[8192];
            while (count<LIMIT) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("检查已停止");
                int n=stream.read(buffer,0,(int)Math.min(buffer.length,LIMIT-count));
                if (n<0) break;
                if (n==0) throw new IOException("读取没有进展");
                count+=n;
            }
        }
        out.append("\n已读 ").append(count).append(" 字节");
        if (size>=0 && count!=Math.min(size,LIMIT)) throw new IOException("实际读到的字节数与声明大小不符");
        if (count==0) out.append("（空文件）");
        else if (count==LIMIT && size!=LIMIT) out.append("（仅试读开头）");
        if (!"*/*".equals(filter)) {
            if (mime==null) throw new IOException("无法确认是否符合文件类型筛选");
            String actual=mime.split(";",2)[0].trim().toLowerCase(Locale.ROOT);
            if (!Intent.normalizeMimeType(filter).equals(actual) &&
                    !(filter.endsWith("/*") && actual.startsWith(filter.substring(0,filter.length()-1)))) {
                throw new IOException("与请求的文件类型不符");
            }
        }
    }
}
