trace window: 5377 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     474.5     5.86   107.91
traversal                                                81     410.8     5.07   107.45
draw-VRI[MainActivity]                                   81     410.2     5.06   107.45
postAndWait                                              81     389.7     4.81   107.32
AndroidOwner:measureAndLayout                            99      45.1     0.46     2.87
animation                                                78      40.6     0.52     3.08
compose:lazy:prefetch:compose                            26      24.6     0.94     1.34
input                                                    81      22.6     0.28     0.62
VRI[MainActivity]                                        81      22.5     0.28     0.62
Record View#draw()                                       81      19.9     0.25     1.60
Compose:recompose                                        28      19.0     0.68     0.97
AndroidOwner:onTouch                                     96      17.8     0.19     0.84
compose:lazy:prefetch:execute:urgent                      8      16.4     2.05     2.69
AndroidOwner:draw                                        81      15.0     0.19     1.47

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               80    2440.5    30.51   173.31
Acquire Swap Image Before Swap                           80    1616.0    20.20    58.06
AcquireNextImageKHR                                      80    1615.9    20.20    58.06
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     80    1615.6    20.20    58.06
dequeueBuffer                                            80    1615.3    20.19    58.05
Drawing  0.00  0.00 #.00 #.00                            80     819.1    10.24   173.22
eglSwapBuffersWithDamageKHR                              80     764.4     9.55   161.98
egl::Surface::swapWithDamage                             80     763.9     9.55   161.97
WindowSurfaceVk::swapImpl                                80     763.6     9.54   161.97
WindowSurfaceVk::present                                 80     763.4     9.54   161.96
QueuePresentKHR                                          80     759.8     9.50   161.93
flush commands                                           80      37.7     0.47    10.31
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    191      31.4     0.16    10.17
~GraphicBuffer                                           80      15.4     0.19     0.34
