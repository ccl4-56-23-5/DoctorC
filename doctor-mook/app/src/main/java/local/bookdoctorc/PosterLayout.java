package local.bookdoctorc;

final class PosterLayout {
    static int shortest(int[] heights){
        int choice=0;
        for(int i=1;i<heights.length;i++)if(heights[i]<heights[choice])choice=i;
        return choice;
    }
    static int height(int width,float ratio){
        return Math.max(1,Math.round(width*ratio));
    }
}
