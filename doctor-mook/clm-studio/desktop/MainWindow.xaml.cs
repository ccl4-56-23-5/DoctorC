using Microsoft.Win32;
using System.Collections.ObjectModel;
using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media.Imaging;

namespace ClmStudio;

public partial class MainWindow : Window
{
    public ObservableCollection<AudioTrack> Tracks { get; } = [];
    private string? _coverPath;
    private BitmapSource? _badged;

    private void Avatar_Click(object sender, RoutedEventArgs e)
    {
        if (_coverPath == null) { StatusText.Text = "请先选择封面。"; return; }
        try
        {
            if (_badged != null)
            {
                using var input = File.OpenRead(_coverPath);
                CoverPreview.Source = BitmapFrame.Create(input, BitmapCreateOptions.IgnoreImageCache, BitmapCacheOption.OnLoad);
                _badged = null;
                AvatarButton.Content = "加头像";
                return;
            }
            var dialog = new OpenFileDialog { Title = "选择右下角头像", Filter = "图片|*.jpg;*.jpeg;*.png;*.webp" };
            if (dialog.ShowDialog(this) != true) return;
            _badged = CoverBadge.Compose(_coverPath, dialog.FileName);
            CoverPreview.Source = _badged;
            AvatarButton.Content = "移除头像";
        }
        catch (Exception ex) { MessageBox.Show(this, ex.Message, "头像读取失败"); }
    }
    private Point _dragOrigin;
    private AudioTrack? _draggedTrack;
    private bool _userOrdered;

    public MainWindow()
    {
        InitializeComponent();
        TrackList.ItemsSource = Tracks;
        Tracks.CollectionChanged += (_, _) => UpdateTrackCount();
    }

    private void AddFiles_Click(object sender, RoutedEventArgs e)
    {
        var dialog = new OpenFileDialog
        {
            Title = "选择一个或多个音视频文件",
            Filter = "音视频文件|" + string.Join(';', ClmV2.MediaExtensions.Select(ext => "*" + ext)) + "|所有文件|*.*",
            Multiselect = true,
            CheckFileExists = true
        };
        if (dialog.ShowDialog(this) != true) return;

        var existing = Tracks.Select(track => track.Path).ToHashSet(StringComparer.OrdinalIgnoreCase);
        var added = dialog.FileNames
            .Where(path => existing.Add(path))
            .Select(path => new AudioTrack(path))
            .ToList();
        EpisodeNames.AddTracks(Tracks, added, _userOrdered);
        StatusText.Text = added.Count == 0 ? "没有新增音视频文件。" : _userOrdered
            ? $"已添加 {added.Count} 个文件，保留原有手动顺序。"
            : $"已添加 {added.Count} 个文件，按数字顺序排列。拖动条目可调整顺序。";
    }

    private void RemoveSelected_Click(object sender, RoutedEventArgs e)
    {
        if (TrackList.SelectedItem is AudioTrack track) Tracks.Remove(track);
        if (Tracks.Count == 0) _userOrdered = false;
        EpisodeNames.RefreshNames(Tracks);
        UpdateTrackCount();
    }

    private void ClearTracks_Click(object sender, RoutedEventArgs e)
    {
        Tracks.Clear();
        _userOrdered = false;
        StatusText.Text = "章节列表已清空。";
    }

    private void ChooseCover_Click(object sender, RoutedEventArgs e)
    {
        var dialog = new OpenFileDialog
        {
            Title = "选择专辑封面",
            Filter = "封面图片|*.jpg;*.jpeg;*.png;*.webp|所有文件|*.*",
            CheckFileExists = true
        };
        if (dialog.ShowDialog(this) != true) return;

        var extension = System.IO.Path.GetExtension(dialog.FileName).ToLowerInvariant();
        if (extension is not (".jpg" or ".jpeg" or ".png" or ".webp"))
        {
            MessageBox.Show(this, "封面格式仅支持 JPEG、PNG 或 WebP。", "不支持的图片格式", MessageBoxButton.OK, MessageBoxImage.Information);
            return;
        }

        _coverPath = dialog.FileName;
        _badged = null;
        AvatarButton.Content = "加头像";
        CoverNameText.Text = System.IO.Path.GetFileName(_coverPath);
        try
        {
            var image = new BitmapImage();
            image.BeginInit();
            image.CacheOption = BitmapCacheOption.OnLoad;
            image.UriSource = new Uri(_coverPath);
            image.EndInit();
            image.Freeze();
            CoverPreview.Source = image;
            CoverPreview.Visibility = Visibility.Visible;
            CoverPlaceholder.Visibility = Visibility.Collapsed;
            StatusText.Text = "封面已载入。";
        }
        catch (Exception exception)
        {
            _coverPath = null;
            CoverNameText.Text = "支持 JPEG、PNG、WebP";
            CoverPreview.Source = null;
            CoverPreview.Visibility = Visibility.Collapsed;
            CoverPlaceholder.Visibility = Visibility.Visible;
            MessageBox.Show(this, $"无法读取这张图片：{exception.Message}", "封面读取失败", MessageBoxButton.OK, MessageBoxImage.Error);
        }
    }

    private async void CreateClm_Click(object sender, RoutedEventArgs e)
    {
        if (Tracks.Count == 0)
        {
            MessageBox.Show(this, "请先添加音视频文件。", "还没有章节", MessageBoxButton.OK, MessageBoxImage.Information);
            return;
        }
        if (_coverPath is null)
        {
            MessageBox.Show(this, "请先选择一张封面图片。", "还没有封面", MessageBoxButton.OK, MessageBoxImage.Information);
            return;
        }

        var passphrase = ContentPassword.Password;
        if (passphrase.Length == 0)
        {
            StatusText.Text = "请输入 CLM 内容口令。";
            ContentPassword.Focus();
            return;
        }

        var dialog = new SaveFileDialog
        {
            Title = "保存 CLM 文件",
            Filter = "CLM 音视频归档 (*.clm)|*.clm",
            AddExtension = true,
            DefaultExt = ".clm",
            FileName = "新建音视频归档.clm",
            OverwritePrompt = true
        };
        if (dialog.ShowDialog(this) != true) return;

        CreateButton.IsEnabled = false;
        var tracks = Tracks.ToArray();
        var cover = _coverPath;
        string? temp = null;
        var title = System.IO.Path.GetFileNameWithoutExtension(dialog.FileName);
        try
        {
            if (_badged != null)
            {
                temp = System.IO.Path.Combine(System.IO.Path.GetTempPath(), Guid.NewGuid().ToString("N") + ".png");
                CoverBadge.Save(_badged, temp);
                cover = temp;
            }
            StatusText.Text = "正在封装音视频和配套弹幕，请稍候…";
            await ClmArchiveWriter.WriteAsync(dialog.FileName, title, tracks, cover, passphrase);
            var size = new FileInfo(dialog.FileName).Length;
            StatusText.Text = $"已生成 {System.IO.Path.GetFileName(dialog.FileName)} · {FormatSize(size)}";
            using var header = new BinaryReader(File.OpenRead(dialog.FileName));
            header.BaseStream.Position = 8;
            var version = header.ReadInt32();
            var hint = version == 3 ? "\n独立弹幕需要MookDoctorC 1.2.14+65或更高版本。" : "";
            MessageBox.Show(this, $"CLM {version} 文件已生成\n{dialog.FileName}{hint}", "封装完成", MessageBoxButton.OK, MessageBoxImage.Information);
        }
        catch (Exception exception)
        {
            StatusText.Text = "封装失败。";
            MessageBox.Show(this, $"封装失败：\n{exception.Message}", "封装失败", MessageBoxButton.OK, MessageBoxImage.Error);
        }
        finally
        {
            CreateButton.IsEnabled = true;
            if (temp != null) File.Delete(temp);
        }
    }

    private void TrackList_PreviewMouseLeftButtonDown(object sender, MouseButtonEventArgs e)
    {
        _dragOrigin = e.GetPosition(TrackList);
        _draggedTrack = (ItemsControl.ContainerFromElement(TrackList, e.OriginalSource as DependencyObject) as ListBoxItem)?.DataContext as AudioTrack;
    }

    private void TrackList_PreviewMouseMove(object sender, MouseEventArgs e)
    {
        if (e.LeftButton != MouseButtonState.Pressed || _draggedTrack is null) return;
        var current = e.GetPosition(TrackList);
        if (Math.Abs(current.X - _dragOrigin.X) < 5 && Math.Abs(current.Y - _dragOrigin.Y) < 5) return;
        DragDrop.DoDragDrop(TrackList, _draggedTrack, DragDropEffects.Move);
        _draggedTrack = null;
    }

    private void TrackList_DragOver(object sender, DragEventArgs e)
    {
        e.Effects = e.Data.GetDataPresent(typeof(AudioTrack)) ? DragDropEffects.Move : DragDropEffects.None;
        e.Handled = true;
    }

    private void TrackList_Drop(object sender, DragEventArgs e)
    {
        if (e.Data.GetData(typeof(AudioTrack)) is not AudioTrack dragged) return;
        var target = (ItemsControl.ContainerFromElement(TrackList, e.OriginalSource as DependencyObject) as ListBoxItem)?.DataContext as AudioTrack;
        var from = Tracks.IndexOf(dragged);
        var to = target is null ? Tracks.Count - 1 : Tracks.IndexOf(target);
        if (from < 0 || to < 0 || from == to) return;
        Tracks.Move(from, to);
        _userOrdered = true;
        TrackList.SelectedItem = dragged;
        StatusText.Text = "播放顺序已更新。";
        e.Handled = true;
    }

    private void UpdateTrackCount() => TrackCountText.Text = $"{Tracks.Count}节";

    private static string FormatSize(long bytes) =>
        bytes >= 1024L * 1024 * 1024 ? $"{bytes / (1024d * 1024 * 1024):0.0} GB" : $"{bytes / (1024d * 1024):0.0} MB";
}
