import os
import sys
import cv2
from PySide6.QtCore import Qt, QThread, QTimer, Signal
from PySide6.QtGui import QColor, QFont, QIcon, QImage, QLinearGradient, QPainter, QPen, QPixmap
from PySide6.QtWidgets import (
    QApplication,
    QFrame,
    QHBoxLayout,
    QLabel,
    QLineEdit,
    QListWidget,
    QListWidgetItem,
    QMainWindow,
    QProgressBar,
    QPushButton,
    QStackedLayout,
    QVBoxLayout,
    QWidget,
)

from mechi_engine import ParsedMediaUrl, download_media, extract_media_url, get_output_dir

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
REPO_DIR = os.path.dirname(BASE_DIR)


def _resolve_asset(local_name: str, repo_rel: str) -> str:
    local_path = os.path.join(BASE_DIR, "assets", local_name)
    if os.path.exists(local_path):
        return local_path
    return os.path.join(REPO_DIR, repo_rel)


SPLASH_VIDEO_PATH = _resolve_asset("splash_cats.mp4", os.path.join("app", "src", "main", "res", "raw", "splash_cats.mp4"))
ICON_PATH = _resolve_asset("ic_launcher.png", os.path.join("app", "src", "main", "res", "mipmap-xxxhdpi", "ic_launcher.png"))

VIDEO_QUALITIES = [
    ("En Yüksek (4K'ya kadar)", "best"),
    ("1080p (Full HD)", "1080"),
    ("720p (HD)", "720"),
    ("480p (Hafif)", "480"),
]

AUDIO_QUALITIES = [
    ("320 kbps (En Yüksek)", "320"),
    ("192 kbps (Yüksek)", "192"),
    ("128 kbps (Standart)", "128"),
]


class DownloadWorker(QThread):
    progress = Signal(int, str)
    finished_ok = Signal(str, int, str)
    failed = Signal(str)

    def __init__(self, url: str, fmt: str, quality: str = "best"):
        super().__init__()
        self.url = url
        self.fmt = fmt
        self.quality = quality

    def run(self):
        try:
            path, size_bytes, tag = download_media(
                self.url, self.fmt, lambda p, msg: self.progress.emit(p, msg), quality=self.quality
            )
            self.finished_ok.emit(path, size_bytes, tag)
        except Exception as exc:
            self.failed.emit(str(exc))


class GradientBrandLabel(QWidget):
    def __init__(self, parent=None):
        super().__init__(parent)
        self.setFixedHeight(44)
        self.setMinimumWidth(240)

    def paintEvent(self, event):
        painter = QPainter(self)
        painter.setRenderHint(QPainter.Antialiasing)
        font = QFont("Segoe UI", 24, QFont.ExtraBold)
        painter.setFont(font)
        fm = painter.fontMetrics()
        t1 = "MeChi "
        t2 = "Save"
        total_w = fm.horizontalAdvance(t1 + t2)
        start_x = (self.width() - total_w) // 2
        baseline_y = (self.height() + fm.ascent() - fm.descent()) // 2

        painter.setPen(QColor("#F3F5F8"))
        painter.drawText(start_x, baseline_y, t1)

        x2 = start_x + fm.horizontalAdvance(t1)
        grad = QLinearGradient(x2, 0, x2 + fm.horizontalAdvance(t2), 0)
        grad.setColorAt(0.0, QColor("#25F4EE"))
        grad.setColorAt(0.5, QColor("#8C7BFF"))
        grad.setColorAt(1.0, QColor("#FE2C55"))
        painter.setPen(QPen(grad, 1))
        painter.drawText(x2, baseline_y, t2)


class SplashWidget(QWidget):
    finished = Signal()

    def __init__(self, parent=None):
        super().__init__(parent)
        self.setStyleSheet("background-color: #0B0D12;")
        layout = QVBoxLayout(self)
        layout.setAlignment(Qt.AlignCenter)
        layout.setContentsMargins(20, 20, 20, 20)
        layout.setSpacing(10)

        self.video_label = QLabel()
        self.video_label.setAlignment(Qt.AlignCenter)
        self.video_label.setFixedSize(340, 240)
        layout.addWidget(self.video_label, alignment=Qt.AlignCenter)

        self.brand = GradientBrandLabel()
        layout.addWidget(self.brand, alignment=Qt.AlignCenter)

        sub = QLabel("Video · Ses · Görsel İndirici")
        sub.setStyleSheet("color: #9EA7B8; font-size: 12px;")
        sub.setAlignment(Qt.AlignCenter)
        layout.addWidget(sub, alignment=Qt.AlignCenter)

        self.cap = cv2.VideoCapture(SPLASH_VIDEO_PATH) if os.path.exists(SPLASH_VIDEO_PATH) else None
        self.timer = QTimer(self)
        self.timer.timeout.connect(self._next_frame)
        if self.cap and self.cap.isOpened():
            self.timer.start(41)
        else:
            QTimer.singleShot(1200, self._finish)

    def _next_frame(self):
        ok, frame = self.cap.read()
        if not ok:
            self._finish()
            return
        rgb = cv2.cvtColor(frame, cv2.COLOR_BGR2RGB)
        h, w, ch = rgb.shape
        qimg = QImage(rgb.data, w, h, ch * w, QImage.Format_RGB888)
        pix = QPixmap.fromImage(qimg).scaled(
            self.video_label.size(), Qt.KeepAspectRatio, Qt.SmoothTransformation
        )
        self.video_label.setPixmap(pix)

    def _finish(self):
        self.timer.stop()
        if self.cap:
            self.cap.release()
            self.cap = None
        self.finished.emit()

    def mousePressEvent(self, event):
        self._finish()


class MeChiMainWindow(QMainWindow):
    def __init__(self):
        super().__init__()
        self.setWindowTitle("MeChi Save")
        self.setFixedSize(390, 740)
        if os.path.exists(ICON_PATH):
            self.setWindowIcon(QIcon(ICON_PATH))

        self.setStyleSheet(
            """
            QMainWindow { background-color: #0B0D12; }
            QLabel { color: #F3F5F8; font-family: 'Segoe UI'; }
            QLineEdit {
                background-color: #0B0D12;
                color: #F3F5F8;
                border: 1px solid #2A3142;
                border-radius: 10px;
                padding: 10px;
                font-size: 13px;
            }
            QLineEdit:focus { border: 1px solid #25F4EE; }
            QProgressBar {
                background-color: #232938;
                border-radius: 3px;
                height: 6px;
                text-align: center;
            }
            QProgressBar::chunk { background-color: #25F4EE; border-radius: 3px; }
            QListWidget {
                background-color: transparent;
                border: none;
                outline: none;
            }
            """
        )

        self.detected: ParsedMediaUrl | None = None
        self.expanded_format: str | None = None
        self.worker: DownloadWorker | None = None

        root = QWidget()
        self.setCentralWidget(root)
        self.stack = QStackedLayout(root)

        self.main_page = self._build_main_page()
        self.splash_page = SplashWidget()
        self.splash_page.finished.connect(lambda: self.stack.setCurrentWidget(self.main_page))

        self.stack.addWidget(self.main_page)
        self.stack.addWidget(self.splash_page)
        self.stack.setCurrentWidget(self.splash_page)

    def _build_main_page(self) -> QWidget:
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setContentsMargins(16, 14, 16, 16)
        layout.setSpacing(12)

        header = QHBoxLayout()
        title = QLabel("MeChi Save")
        title.setStyleSheet("font-size: 20px; font-weight: bold;")
        header.addWidget(title)
        header.addStretch()

        btn_folder = QPushButton("Klasör")
        btn_folder.setCursor(Qt.PointingHandCursor)
        btn_folder.setStyleSheet(
            "QPushButton { background-color: #141821; color: #25F4EE; border: 1px solid #2A3142; border-radius: 8px; padding: 6px 10px; font-size: 12px; font-weight: 600; }"
        )
        btn_folder.clicked.connect(lambda: os.startfile(get_output_dir()))
        header.addWidget(btn_folder)
        layout.addLayout(header)

        card = QFrame()
        card.setStyleSheet("QFrame { background-color: #141821; border-radius: 16px; }")
        card_layout = QVBoxLayout(card)
        card_layout.setContentsMargins(14, 14, 14, 14)
        card_layout.setSpacing(10)

        input_row = QHBoxLayout()
        input_row.setSpacing(6)
        self.url_input = QLineEdit()
        self.url_input.setPlaceholderText("Video veya ücretsiz görsel linkini yapıştır...")
        self.url_input.textChanged.connect(self._on_text_changed)
        input_row.addWidget(self.url_input)

        self.btn_clear = QPushButton("✕")
        self.btn_clear.setFixedSize(36, 38)
        self.btn_clear.setStyleSheet(
            "QPushButton { background-color: #1C2230; color: #9EA7B8; border-radius: 10px; font-weight: bold; }"
        )
        self.btn_clear.clicked.connect(lambda: self.url_input.setText(""))
        input_row.addWidget(self.btn_clear)
        card_layout.addLayout(input_row)

        self.btn_paste = QPushButton("Yapıştır")
        self.btn_paste.setCursor(Qt.PointingHandCursor)
        self.btn_paste.setStyleSheet(
            "QPushButton { background-color: #25F4EE; color: #0B0D12; border-radius: 10px; padding: 11px; font-size: 14px; font-weight: bold; }"
        )
        self.btn_paste.clicked.connect(self._on_paste_clicked)
        card_layout.addWidget(self.btn_paste)

        self.action_row = QWidget()
        ar_layout = QHBoxLayout(self.action_row)
        ar_layout.setContentsMargins(0, 0, 0, 0)
        ar_layout.setSpacing(8)

        self.btn_mp4 = QPushButton("MPEG4 ▾")
        self.btn_mp4.setCursor(Qt.PointingHandCursor)
        self.btn_mp4.setStyleSheet(
            "QPushButton { background: transparent; color: #25F4EE; border: 1px solid #2A3142; border-radius: 10px; padding: 9px; font-weight: bold; }"
        )
        self.btn_mp4.clicked.connect(lambda: self._toggle_quality_menu("MPEG4"))

        self.btn_mp3 = QPushButton("MP3 ▾")
        self.btn_mp3.setCursor(Qt.PointingHandCursor)
        self.btn_mp3.setStyleSheet(
            "QPushButton { background-color: #FE2C55; color: #FFFFFF; border-radius: 10px; padding: 9px; font-weight: bold; }"
        )
        self.btn_mp3.clicked.connect(lambda: self._toggle_quality_menu("MP3"))

        self.btn_img = QPushButton("Görseli İndir (HD)")
        self.btn_img.setCursor(Qt.PointingHandCursor)
        self.btn_img.setStyleSheet(
            "QPushButton { background: transparent; color: #25F4EE; border: 1px solid #2A3142; border-radius: 10px; padding: 9px; font-weight: bold; }"
        )
        self.btn_img.clicked.connect(lambda: self._start_download("IMAGE", "best"))

        ar_layout.addWidget(self.btn_mp4)
        ar_layout.addWidget(self.btn_mp3)
        ar_layout.addWidget(self.btn_img)
        self.action_row.setVisible(False)
        card_layout.addWidget(self.action_row)

        self.quality_panel = QFrame()
        self.quality_panel.setStyleSheet(
            "QFrame { background-color: #0E1118; border: 1px solid #262D3D; border-radius: 10px; }"
        )
        self.quality_layout = QVBoxLayout(self.quality_panel)
        self.quality_layout.setContentsMargins(6, 6, 6, 6)
        self.quality_layout.setSpacing(4)
        self.quality_panel.setVisible(False)
        card_layout.addWidget(self.quality_panel)

        self.progress_bar = QProgressBar()
        self.progress_bar.setRange(0, 100)
        self.progress_bar.setTextVisible(False)
        self.progress_bar.setVisible(False)
        card_layout.addWidget(self.progress_bar)

        self.status_label = QLabel("Hazır. Video veya ücretsiz görsel linki yapıştırın.")
        self.status_label.setWordWrap(True)
        self.status_label.setStyleSheet("color: #9EA7B8; font-size: 12px;")
        card_layout.addWidget(self.status_label)

        self.error_label = QLabel("")
        self.error_label.setWordWrap(True)
        self.error_label.setStyleSheet(
            "background-color: #2A1620; color: #FF5C77; border-radius: 8px; padding: 8px; font-size: 12px;"
        )
        self.error_label.setVisible(False)
        card_layout.addWidget(self.error_label)

        layout.addWidget(card)

        list_title = QLabel("İndirilenler")
        list_title.setStyleSheet("color: #9EA7B8; font-size: 13px; font-weight: 600;")
        layout.addWidget(list_title)

        self.recent_list = QListWidget()
        self.recent_list.setSpacing(6)
        layout.addWidget(self.recent_list, stretch=1)

        return page

    def _on_paste_clicked(self):
        clip = QApplication.clipboard().text().strip()
        if not clip:
            return
        self.expanded_format = None
        self.quality_panel.setVisible(False)
        self.url_input.blockSignals(True)
        self.url_input.setText(clip)
        self.url_input.blockSignals(False)
        self._process_input(clip)

    def _on_text_changed(self, text: str):
        self._process_input(text)

    def _process_input(self, text: str):
        self.error_label.setVisible(False)
        parsed = extract_media_url(text)
        self.detected = parsed
        if not parsed:
            self.expanded_format = None
            self.action_row.setVisible(False)
            self.quality_panel.setVisible(False)
            return

        is_busy = self.worker is not None and self.worker.isRunning()
        self._update_action_buttons(parsed, not is_busy)
        if not is_busy:
            self.status_label.setText(f"{parsed.platform_name} bağlantısı algılandı. Format seçin.")

    def _update_action_buttons(self, parsed: ParsedMediaUrl, visible: bool):
        self.action_row.setVisible(visible)
        is_img = parsed.kind == "FREE_IMAGE"
        self.btn_img.setVisible(is_img)
        self.btn_mp4.setVisible(not is_img)
        self.btn_mp3.setVisible(not is_img)
        if is_img or not visible:
            self.expanded_format = None
            self.quality_panel.setVisible(False)

    def _toggle_quality_menu(self, fmt: str):
        if self.expanded_format == fmt:
            self.expanded_format = None
            self.quality_panel.setVisible(False)
            self.btn_mp4.setText("MPEG4 ▾")
            self.btn_mp3.setText("MP3 ▾")
            return

        self.expanded_format = fmt
        self.btn_mp4.setText("MPEG4 ▴" if fmt == "MPEG4" else "MPEG4 ▾")
        self.btn_mp3.setText("MP3 ▴" if fmt == "MP3" else "MP3 ▾")

        while self.quality_layout.count():
            child = self.quality_layout.takeAt(0)
            if child.widget():
                child.widget().deleteLater()

        options = VIDEO_QUALITIES if fmt == "MPEG4" else AUDIO_QUALITIES
        accent = "#25F4EE" if fmt == "MPEG4" else "#FE2C55"
        for label, q_code in options:
            btn = QPushButton(f"{label}")
            btn.setCursor(Qt.PointingHandCursor)
            btn.setStyleSheet(
                f"QPushButton {{ background-color: #141821; color: #F3F5F8; text-align: left; padding: 9px 12px; border-radius: 8px; font-size: 13px; border: 1px solid #1E2433; }}"
                f"QPushButton:hover {{ border: 1px solid {accent}; color: {accent}; }}"
            )
            btn.clicked.connect(lambda _checked=False, f=fmt, q=q_code: self._start_download(f, q))
            self.quality_layout.addWidget(btn)

        self.quality_panel.setVisible(True)

    def _start_download(self, fmt: str, quality: str):
        if not self.detected:
            return
        if self.worker and self.worker.isRunning():
            return
        self.expanded_format = None
        self.quality_panel.setVisible(False)
        self.btn_mp4.setText("MPEG4 ▾")
        self.btn_mp3.setText("MP3 ▾")
        self.error_label.setVisible(False)
        self.action_row.setVisible(False)
        self.btn_paste.setEnabled(False)
        self.progress_bar.setValue(5)
        self.progress_bar.setVisible(True)
        self.status_label.setText("Başlatılıyor...")

        self.worker = DownloadWorker(self.detected.url, fmt, quality=quality)
        self.worker.progress.connect(self._on_progress)
        self.worker.finished_ok.connect(self._on_finished)
        self.worker.failed.connect(self._on_failed)
        self.worker.start()

    def _on_progress(self, pct: int, msg: str):
        self.progress_bar.setValue(pct)
        self.status_label.setText(msg)

    def _on_finished(self, path: str, size_bytes: int, tag: str):
        self.progress_bar.setValue(100)
        self.progress_bar.setVisible(False)
        self.btn_paste.setEnabled(True)
        self.detected = None
        self.url_input.blockSignals(True)
        self.url_input.setText("")
        self.url_input.blockSignals(False)
        self.action_row.setVisible(False)
        self.quality_panel.setVisible(False)
        fname = os.path.basename(path)
        self.status_label.setText(f"Kaydedildi: Downloads/MeChiSave/{fname}")
        self._add_recent_item(path, size_bytes, tag)

    def _on_failed(self, err: str):
        self.progress_bar.setVisible(False)
        self.btn_paste.setEnabled(True)
        if self.detected:
            self._update_action_buttons(self.detected, True)
        self.status_label.setText("İndirme başarısız")
        self.error_label.setText(err)
        self.error_label.setVisible(True)

    def _add_recent_item(self, path: str, size_bytes: int, tag: str):
        item_widget = QFrame()
        item_widget.setStyleSheet("QFrame { background-color: #141821; border-radius: 12px; }")
        row = QHBoxLayout(item_widget)
        row.setContentsMargins(12, 8, 10, 8)
        row.setSpacing(8)

        col = QVBoxLayout()
        col.setSpacing(2)
        name_lbl = QLabel(os.path.basename(path))
        name_lbl.setStyleSheet("font-size: 13px; font-weight: 600;")
        mb = size_bytes / (1024 * 1024)
        meta_lbl = QLabel(f"{tag} • {mb:.2f} MB")
        meta_lbl.setStyleSheet("color: #9EA7B8; font-size: 11px;")
        col.addWidget(name_lbl)
        col.addWidget(meta_lbl)
        row.addLayout(col, stretch=1)

        btn_open = QPushButton("Aç")
        btn_open.setCursor(Qt.PointingHandCursor)
        btn_open.setStyleSheet(
            "QPushButton { background: transparent; color: #25F4EE; font-weight: bold; padding: 6px 10px; }"
        )
        btn_open.clicked.connect(lambda: os.startfile(path))
        row.addWidget(btn_open)

        list_item = QListWidgetItem()
        list_item.setSizeHint(item_widget.sizeHint())
        self.recent_list.insertItem(0, list_item)
        self.recent_list.setItemWidget(list_item, item_widget)


def main():
    app = QApplication(sys.argv)
    win = MeChiMainWindow()
    win.show()
    sys.exit(app.exec())


if __name__ == "__main__":
    main()
